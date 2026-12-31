/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/** One message waiting for a phone's next poll. [handedMs]: a ring that a poll took, but that the phone hasn't confirmed. */
@Immutable
internal data class PhoneMessage(val type: String, val body: String, val atMs: Long, val handedMs: Long? = null)

/** A paired phone as last heard by its poll. Only phones polling this Portal appear. */
@Immutable
internal data class CallPhone(
    val id: String,
    val name: String,
    val seenMs: Long,
    /** Phase 2b: this phone's id on each Portal it is paired with (it says so in every poll). */
    val aliases: Map<String, String> = emptyMap(),
    /** "Ring when Portal Toolkit is closed" is on there (its background long-poll keeps it reachable). */
    val background: Boolean = false,
    /** A long-poll from it is parked here until this time: it hears a ring at once. */
    val parkedUntilMs: Long = 0L,
) {
  fun contact() = CallContact(id, name, kind = CallContact.Kind.PHONE)
  /** It can ring now: Portal Toolkit is open (polls every 1.5 s), or its background poll is parked here. */
  fun reachable(nowMs: Long) = nowMs - seenMs <= CallPhones.REACHABLE_MS || parkedUntilMs >= nowMs
  /** Its id on [portalId], or null when it isn't paired with that Portal. */
  fun idOn(portalId: String): String? = aliases[portalId]
  fun pairedWith(portalId: String): Boolean = portalId in aliases
}

/** Pure mailbox and directory rules (JVM-tested); [CallPhoneMailbox] holds the live state. */
internal object CallPhones {
  /** A phone that hasn't polled for this long isn't open, so it can't ring. */
  const val REACHABLE_MS = 6_000L
  /** A message the phone didn't collect in this time is stale (its ring is long over). */
  const val MESSAGE_TTL_MS = 30_000L
  /**
   * A poll can take a ring to a phone that is gone (the app was killed, the Wi-Fi dropped). Without a word from the phone about
   * that call for this long, its next poll gets the ring again. A phone that has it says so within about 0.8 s.
   */
  const val RING_AGAIN_MS = 1_500L
  const val MAX_QUEUE = 32
  const val MAX_PHONES = 8
  /** Longest a background poll may wait here for a message (the phone asks; the Portal caps). */
  const val MAX_WAIT_MS = 25_000L
  /**
   * Parked long-polls hold one of the agent's HTTP threads each; never more than this at once,
   * so the companion and fleet routes always have threads. Extra phones are told to short-poll.
   */
  const val MAX_PARKED = 2

  /** How long this poll may park: what the phone asked, unless the parking spaces are taken. */
  fun grantWait(requestedMs: Long, parkedNow: Int): Long =
      if (parkedNow >= MAX_PARKED) 0L else requestedMs.coerceIn(0L, MAX_WAIT_MS)

  fun enqueue(queue: List<PhoneMessage>, msg: PhoneMessage): List<PhoneMessage> =
      (fresh(queue, msg.atMs) + msg).takeLast(MAX_QUEUE)

  /** What still counts. A ring somebody took is over once the Portal would have given up on it. */
  fun fresh(queue: List<PhoneMessage>, nowMs: Long): List<PhoneMessage> = queue.filter {
    if (it.handedMs == null) nowMs - it.atMs <= MESSAGE_TTL_MS else nowMs - it.atMs < CallTimings.DIAL_ACK_MS
  }

  /** What a poll gets, and what stays: a ring, until the phone says something about its call ([confirmed]). */
  data class Taken(val messages: List<PhoneMessage>, val left: List<PhoneMessage>)

  fun take(queue: List<PhoneMessage>, nowMs: Long): Taken {
    val fresh = fresh(queue, nowMs)
    return Taken(fresh.filter { waitMs(it, nowMs) == 0L }.map { it.copy(handedMs = null) }, fresh.mapNotNull {
      when {
        waitMs(it, nowMs) > 0L -> it
        it.type == CallWire.RING -> it.copy(handedMs = nowMs)
        else -> null
      }
    })
  }

  /** How long until a poll would get something: 0 now, null when there is nothing to wait for. */
  fun waitMs(queue: List<PhoneMessage>, nowMs: Long): Long? = fresh(queue, nowMs).minOfOrNull { waitMs(it, nowMs) }

  private fun waitMs(message: PhoneMessage, nowMs: Long): Long =
      message.handedMs?.let { (it + RING_AGAIN_MS - nowMs).coerceAtLeast(0L) } ?: 0L

  /** [queue] without the ring of call [callId]; every other call's ring and every other message stays, in order. */
  fun withoutRing(queue: List<PhoneMessage>, callId: String): List<PhoneMessage> = queue.filterNot { isRing(it, callId) }

  /**
   * [queue] after the phone said something about call [callId]: it has the ring that a poll took. One that no poll took yet stays:
   * the phone was asked into the same call again, and what it says is still about the first time.
   */
  fun confirmed(queue: List<PhoneMessage>, callId: String): List<PhoneMessage> =
      queue.filterNot { it.handedMs != null && isRing(it, callId) }

  private fun isRing(message: PhoneMessage, callId: String) =
      message.type == CallWire.RING && JSONObject(message.body).optString("i") == callId

  fun heard(list: List<CallPhone>, phone: CallPhone): List<CallPhone> =
      (listOf(phone) + list.filterNot { it.id == phone.id }).take(MAX_PHONES)

  fun parked(list: List<CallPhone>, id: String, untilMs: Long): List<CallPhone> =
      list.map { if (it.id == id) it.copy(parkedUntilMs = untilMs) else it }
}

/**
 * Phones have no server, so whatever this Portal "sends" a phone waits here until Portal Toolkit
 * polls (`POST /remote/call/poll`). In memory only: nothing about calls is persisted for phones.
 * Thread-safe (the HTTP pool polls, the main thread posts).
 */
internal object CallPhoneMailbox {
  private val lock = Any()
  private val queues = HashMap<String, List<PhoneMessage>>()
  private val mutablePhones = MutableStateFlow<List<CallPhone>>(emptyList())
  /** Phones heard recently, newest first (the Calls app lists them as contacts). */
  val phones: StateFlow<List<CallPhone>> = mutablePhones.asStateFlow()

  /** The poll parked for each phone: the newest one only. */
  private val parked = HashMap<String, Any>()

  fun post(phoneId: String, type: String, body: JSONObject, nowMs: Long) = synchronized(lock) {
    queues[phoneId] = CallPhones.enqueue(queues[phoneId].orEmpty(), PhoneMessage(type, body.toString(), nowMs))
    (lock as Object).notifyAll()
  }

  /** This Portal stopped ringing the phone for [callId]: opened only now, it must not ring for a call that is over. */
  fun dropRing(phoneId: String, callId: String) = synchronized(lock) {
    queues[phoneId]?.let { queues[phoneId] = CallPhones.withoutRing(it, callId) }
    Unit
  }

  /** The phone said something about [callId]: it has that ring, and after a "no" it would ring a second time. */
  fun confirmRing(phoneId: String, callId: String) = synchronized(lock) {
    queues[phoneId]?.let { queues[phoneId] = CallPhones.confirmed(it, callId) }
    Unit
  }

  /** Something else is waiting for the phone (a video message): end its parked poll now. */
  fun wake() = synchronized(lock) { (lock as Object).notifyAll() }

  data class Polled(val messages: List<PhoneMessage>, val waitedMs: Long, val grantedMs: Long)

  /**
   * The phone polled: record it as reachable and hand over its fresh messages. A background poll ([info] `w` > 0) parks here
   * until a message arrives or the wait runs out, so a ring reaches a phone whose Portal Toolkit is closed within moments.
   * A newer poll of the same phone ends the parked one at once and empty: that one may belong to an app that was killed, and
   * would take the ring with it. [clock] is wall-clock ms.
   */
  fun poll(phoneId: String, info: CallPhoneWire.PollInfo, nowMs: Long, clock: () -> Long = System::currentTimeMillis,
           extraWaiting: () -> Boolean = { false }): Polled {
    val ticket = Any()
    val until = synchronized(lock) {
      if (parked.remove(phoneId) != null) (lock as Object).notifyAll()
      mutablePhones.update { CallPhones.heard(it, CallPhone(phoneId, info.name, nowMs, info.aliases, info.background)) }
      val mail = CallPhones.waitMs(queues[phoneId].orEmpty(), nowMs) == 0L || extraWaiting()
      val granted = if (mail) 0L else CallPhones.grantWait(info.waitMs, parked.size)
      if (granted <= 0L) return Polled(take(phoneId, nowMs), 0L, 0L)
      parked[phoneId] = ticket
      mutablePhones.update { CallPhones.parked(it, phoneId, nowMs + granted) }
      nowMs + granted
    }
    try {
      synchronized(lock) {
        while (parked[phoneId] === ticket) {
          val now = clock()
          val next = CallPhones.waitMs(queues[phoneId].orEmpty(), now)
          if (next == 0L || extraWaiting() || now >= until) break
          (lock as Object).wait(minOf(until - now, next ?: Long.MAX_VALUE))
        }
      }
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    } catch (e: Exception) {
      synchronized(lock) { if (parked[phoneId] === ticket) parked.remove(phoneId) }
      throw e
    }
    return synchronized(lock) {
      val end = clock()
      val newest = parked[phoneId] === ticket
      if (newest) {
        parked.remove(phoneId)
        // Seen now; no longer parked (it re-polls at once).
        mutablePhones.update { list -> list.map { if (it.id == phoneId) it.copy(seenMs = end, parkedUntilMs = 0L) else it } }
      }
      Polled(if (newest) take(phoneId, end) else emptyList(), end - nowMs, until - nowMs)
    }
  }

  /** Under [lock]. */
  private fun take(phoneId: String, nowMs: Long): List<PhoneMessage> {
    val taken = CallPhones.take(queues.remove(phoneId).orEmpty(), nowMs)
    if (taken.left.isNotEmpty()) queues[phoneId] = taken.left
    return taken.messages
  }

  fun phone(id: String): CallPhone? = phones.value.firstOrNull { it.id == id }
}
