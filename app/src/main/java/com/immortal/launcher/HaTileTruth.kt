/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * What the Home Assistant card may claim about each pinned entity: the last answer, a tap on its way, and a tap
 * that failed. Pure; [HaTileRunner] feeds it. [clock] orders taps and reads, so an answer to a read that began
 * before a tap never overwrites that tap.
 */
internal data class HaTileTruth(
    val connection: Long = 0L,
    val clock: Long = 0L,
    private val since: Long = 0L,
    private val tiles: Map<String, Tile> = emptyMap(),
) {
  /** [want] is null where a tap has no On or Off to promise: scenes, locks, covers, a state never read. */
  internal data class Tap(val id: Long, val sent: Boolean?, val want: Boolean?, val sending: Boolean, val follows: Long? = null)

  internal data class Failed(val tapId: Long, val want: Boolean?, val before: String?)

  internal data class Tile(
      val last: HaClient.EntityState? = null,
      val missed: Int = 0,
      val tap: Tap? = null,
      val failed: Failed? = null,
      val changedAt: Long = 0L,
      val readAt: Long = 0L,
  )

  /** [dim]: the value is old, the last reads failed. */
  data class View(val status: String, val on: Boolean, val dim: Boolean, val failed: Boolean)

  private fun tile(id: String) = tiles[id] ?: Tile()

  private fun with(id: String, tile: Tile, now: Long = clock) = copy(clock = now, tiles = tiles + (id to tile))

  fun last(id: String): HaClient.EntityState? = tiles[id]?.last

  /** Another server or key: nothing known so far counts any more, nor any answer still on its way. */
  fun forConnection(revision: Long): HaTileTruth =
      if (revision == connection) this
      else HaTileTruth(connection = revision, clock = clock + 1, since = clock + 1)

  /** Marks the start of a read; hand the new [clock] back to [read]. */
  fun startRead(): HaTileTruth = copy(clock = clock + 1)

  /** A second tap while the first is on its way only changes what is wanted; see [answered]. */
  fun tap(id: String): HaTileTruth {
    val tile = tile(id)
    val tap = tile.tap
    if (tap != null && tap.sending) {
      return if (tap.want == null) this else with(id, tile.copy(tap = tap.copy(want = !tap.want)))
    }
    val shown = tap?.want ?: tile.last?.takeIf { knowsOnOff(it) }?.on
    val want = if (promisesOnOff(id) && shown != null) !shown else null
    val now = clock + 1
    return with(id, tile.copy(tap = Tap(now, want, want, sending = true), failed = null, changedAt = now), now)
  }

  /** The tap being sent for [id], if any. */
  fun sending(id: String): Long? = tiles[id]?.tap?.takeIf { it.sending }?.id

  /** The state to ask for with the tap being sent; null when there is none to name. */
  fun asked(id: String): Boolean? = tiles[id]?.tap?.sent

  /** The person's own next tap, made while [tapId] was on its way. Never a repeat of a failed one. */
  fun nextAfter(id: String, tapId: Long): Long? = tiles[id]?.tap?.takeIf { it.sending && it.follows == tapId }?.id

  fun settling(id: String, tapId: Long): Boolean = tiles[id]?.tap?.let { it.id == tapId && !it.sending } == true

  fun failed(id: String, tapId: Long): Boolean = tiles[id]?.failed?.tapId == tapId

  /** Home Assistant accepted or refused [tapId]. */
  fun answered(id: String, tapId: Long, ok: Boolean): HaTileTruth {
    val tile = tile(id)
    val tap = tile.tap?.takeIf { it.id == tapId && it.sending } ?: return this
    val now = clock + 1
    if (!ok) {
      // Tapped again meanwhile: what the person wants now is what it still is.
      val failed = if (tap.want == tap.sent) Failed(tapId, tap.sent, tile.last?.rawState) else null
      return with(id, tile.copy(tap = null, failed = failed, changedAt = now), now)
    }
    val last = if (tap.sent == null) tile.last
        else tile.last?.copy(on = tap.sent, rawState = if (tap.sent) "on" else "off")
    val next = when {
      isScene(id) -> null
      tap.want != tap.sent -> Tap(now, tap.want, tap.want, sending = true, follows = tapId)
      else -> tap.copy(sending = false)
    }
    val missed = if (tap.sent == null) tile.missed else 0
    return with(id, tile.copy(last = last, missed = missed, tap = next, changedAt = now), now)
  }

  /** A whole round: an entity missing from [answers] could not be read. */
  fun readAll(started: Long, ids: List<String>, answers: List<HaClient.EntityState>): HaTileTruth {
    val byId = answers.associateBy { it.entityId }
    return ids.fold(this) { truth, id ->
      val answer = byId[id]
      if (answer != null) truth.read(id, started, answer)
      else if (!truth.accepts(id, started)) truth
      else truth.with(id, truth.tile(id).let { it.copy(missed = it.missed + 1) })
    }
  }

  /**
   * One answer to a read that began at [started]. Until [lastLook] a device may still be on its way to the state
   * it accepted; after that, what it says is what the tile shows.
   */
  fun read(id: String, started: Long, answer: HaClient.EntityState?, lastLook: Boolean = false): HaTileTruth {
    if (!accepts(id, started)) return this
    val tile = tile(id)
    val tap = tile.tap
    if (answer == null) return if (lastLook) with(id, tile.copy(tap = null)) else this
    val seen = tile.copy(last = answer, missed = 0, readAt = started)
    if (tap == null) return with(id, seen.copy(failed = tile.failed?.takeUnless { happenedAfterAll(it, answer) }))
    val arrived = tap.want != null && knowsOnOff(answer) && answer.on == tap.want
    return when {
      arrived || endsByItself(id) -> with(id, seen.copy(tap = null))
      tap.want == null -> with(id, seen.copy(tap = tap.takeUnless { lastLook }))
      // Not used, so not remembered as read: the last look may have begun before this one.
      !lastLook -> with(id, tile.copy(missed = 0))
      else -> with(id, seen.copy(tap = null,
          // Without power or out of reach: nobody knows, so the dash says enough.
          failed = if (known(answer)) Failed(tap.id, tap.want, answer.rawState) else null))
    }
  }

  /** The few seconds of "Didn't switch" for [tapId] are over. */
  fun noteOver(id: String, tapId: Long): HaTileTruth =
      if (failed(id, tapId)) with(id, tile(id).copy(failed = null)) else this

  fun view(id: String): View {
    val tile = tile(id)
    val want = tile.tap?.want
    val last = tile.last
    val on = want ?: last?.on ?: false
    val status = when {
      tile.failed != null -> if (isScene(id)) "Didn't run" else "Didn't switch"
      isScene(id) -> "Scene"
      want != null -> if (want) "On" else "Off"
      last == null || !known(last) -> UNKNOWN
      last.on -> "On"
      knowsOnOff(last) -> "Off"
      else -> last.rawState.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
    return View(status, on, dim = !isScene(id) && last != null && tile.missed >= OLD_AFTER_MISSES, failed = tile.failed != null)
  }

  /** The value of a read-only tile. */
  fun value(id: String): String =
      last(id)?.takeIf { known(it) }?.displayValue?.ifBlank { UNKNOWN } ?: UNKNOWN

  private fun accepts(id: String, started: Long): Boolean {
    val tile = tile(id)
    return started > since && started > tile.changedAt && started >= tile.readAt && tile.tap?.sending != true
  }

  /** A lost reply is not a lost tap: the device may have done it anyway. */
  private fun happenedAfterAll(failed: Failed, answer: HaClient.EntityState): Boolean = when {
    !known(answer) -> false
    failed.want != null -> knowsOnOff(answer) && answer.on == failed.want
    else -> failed.before != null && answer.rawState != failed.before
  }

  companion object {
    const val UNKNOWN = "—"
    const val OLD_AFTER_MISSES = 2

    /** Tapping these promises nothing: the tile shows only what was read. */
    private val NEVER_PROMISED = setOf("scene", "lock", "cover")

    private fun domain(id: String) = id.substringBefore('.', "")

    fun isScene(id: String): Boolean = domain(id) == "scene"

    /** By domain alone, so a sensor that can't be read never becomes a switch. */
    fun isReadOnly(id: String): Boolean = HaClient.parseState(JSONObject().put("entity_id", id)).readable

    private fun promisesOnOff(id: String) = domain(id) !in NEVER_PROMISED

    /** A script is On only while it runs, so Off soon after a tap is no failure. */
    fun endsByItself(id: String) = domain(id) == "script"

    private fun known(state: HaClient.EntityState) = state.rawState.lowercase() !in setOf("", "unknown", "unavailable")

    private fun knowsOnOff(state: HaClient.EntityState) = state.on || state.rawState.equals("off", ignoreCase = true)
  }
}

/**
 * How the card reaches Home Assistant. Each call goes off the main thread by itself and is exactly one request,
 * whatever comes back: a lost reply may belong to a tap that worked.
 */
internal interface HaTileLink {
  /** Entities that could not be read are left out. */
  suspend fun read(ids: List<String>): List<HaClient.EntityState>
  suspend fun runScene(id: String): Boolean
  suspend fun turn(id: String, on: Boolean): Boolean
  /** Only where the state to ask for is not known. */
  suspend fun toggle(id: String): Boolean
}

/** Sends taps and reads, and keeps [truth]. Main thread only. */
internal class HaTileRunner(
    connection: Long,
    private val link: HaTileLink,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
  var truth by mutableStateOf(HaTileTruth(connection))
    private set

  fun connectionIs(revision: Long) { truth = truth.forConnection(revision) }

  suspend fun readAll(ids: List<String>) {
    truth = truth.startRead()
    val started = truth.clock
    val answers = link.read(ids)
    truth = truth.readAll(started, ids, answers)
  }

  suspend fun tap(id: String) {
    val alreadySending = truth.sending(id) != null
    truth = truth.tap(id)
    // The tap already on its way picks up the change of mind when it comes back.
    if (alreadySending) return
    var tapId = truth.sending(id) ?: return
    var ok = false
    while (true) {
      ok = send(id) // before reading truth: it moves on while this waits
      truth = truth.answered(id, tapId, ok)
      tapId = truth.nextAfter(id, tapId) ?: break
    }
    if (!ok) {
      // Also when a second tap took the first one back: the lost reply may hide a tap that worked.
      // The look can take as long as the tap did; the note must not wait for it.
      coroutineScope {
        launch { look(id, lastLook = false) }
        endNote(id, tapId)
      }
    } else {
      settle(id, tapId)
      if (truth.failed(id, tapId)) endNote(id, tapId)
      if (HaTileTruth.endsByItself(id)) {
        pause(SCRIPT_MS)
        look(id, lastLook = false)
      }
    }
  }

  private suspend fun endNote(id: String, tapId: Long) {
    pause(NOTE_MS)
    truth = truth.noteOver(id, tapId)
    look(id, lastLook = false)
  }

  private suspend fun send(id: String): Boolean {
    val want = truth.asked(id)
    return when {
      HaTileTruth.isScene(id) -> link.runScene(id)
      want != null -> link.turn(id, want)
      else -> link.toggle(id)
    }
  }

  private suspend fun settle(id: String, tapId: Long) {
    LOOKS_AFTER_MS.forEachIndexed { index, wait ->
      if (!truth.settling(id, tapId)) return
      if (wait > 0) pause(wait)
      if (!truth.settling(id, tapId)) return
      look(id, lastLook = index == LOOKS_AFTER_MS.lastIndex)
    }
  }

  private suspend fun look(id: String, lastLook: Boolean) {
    truth = truth.startRead()
    val started = truth.clock
    val answer = link.read(listOf(id)).firstOrNull()
    truth = truth.read(id, started, answer, lastLook)
  }

  companion object {
    const val NOTE_MS = 5_000L
    /** Pauses before each look at a device that accepted a tap; slow ones take up to 15 s to report it. */
    val LOOKS_AFTER_MS = listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L)
    /** A short script has ended by then. */
    const val SCRIPT_MS = 3_000L
  }
}
