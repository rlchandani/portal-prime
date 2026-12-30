/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.SecureRandom

/** A video message waiting on this Portal for a phone to collect it (sealed under the transit key). */
@Immutable
internal data class PhoneOutMessage(
    val id: String,
    /** This Portal's id for the phone (token-bound). */
    val phoneId: String,
    val fromName: String,
    val durationMs: Long,
    val sealedBytes: Long,
    val chunks: Int,
    val audioOnly: Boolean,
    val atMs: Long,
    val callId: String? = null,
    /** Its first date, while that is ahead of the clock ([SavedRows.dated]). Only on this Portal. */
    val laterMs: Long? = null,
    /** Part of its age that no steady clock measured ([SealedIndex.aged]). Only on this Portal. */
    val uncountedMs: Long = 0L,
)

/**
 * Pure rules for the phone outbox (JVM-tested). A phone has no server, so a message for it waits
 * here, already sealed chunk by chunk under the household-derived transit key, until Portal
 * Toolkit collects it (`/remote/call/msg/get`) and confirms (`/remote/call/msg/ack`). It is then
 * deleted. Uncollected messages go after [KEEP_MS] (the mock's "deleted on delivery, ≤ 7 days").
 */
internal object PhoneOutbox {
  const val MAX_PER_PHONE = 5
  const val MAX_TOTAL_BYTES = 150L * 1024 * 1024
  const val KEEP_MS = 7L * 24 * 60 * 60_000L

  enum class Refusal(val code: String) { FULL("full"), TOO_LARGE("too_large"), NO_SPACE("no_space") }

  fun canQueue(list: List<PhoneOutMessage>, phoneId: String, sealedBytes: Long, freeBytes: Long): Refusal? = when {
    sealedBytes <= 0 || CallMessageCrypto.plainLength(sealedBytes) > CallMessageLimits.MAX_BYTES -> Refusal.TOO_LARGE
    list.count { it.phoneId == phoneId } >= MAX_PER_PHONE -> Refusal.FULL
    list.sumOf { it.sealedBytes } + sealedBytes > MAX_TOTAL_BYTES -> Refusal.FULL
    freeBytes - sealedBytes < CallMessageLimits.MIN_FREE_BYTES -> Refusal.NO_SPACE
    else -> null
  }

  /**
   * Drops what waited longer than [KEEP_MS]. One dated after [nowMs] stays: the clock can be behind at boot. One queued
   * while the clock wasn't set yet, or ran ahead, gets its date once it is right ([SavedRows.dated]).
   * Nothing gets old by a jump of the clock since [lastMs], the last look, and nothing changes while it isn't set.
   */
  fun prune(list: List<PhoneOutMessage>, nowMs: Long, lastMs: Long? = null): List<PhoneOutMessage> {
    if (nowMs < SavedRows.CLOCK_SET_MS) return list
    val jump = SealedIndex.jump(lastMs, nowMs)
    return list.map { m ->
      val (date, uncounted) = SealedIndex.aged(SavedRows.Dated(m.atMs, m.laterMs), m.uncountedMs, jump, nowMs, KEEP_MS)
      m.copy(atMs = date.atMs, laterMs = date.laterMs, uncountedMs = uncounted)
    }.filter { nowMs - it.atMs - it.uncountedMs <= KEEP_MS }
  }

  /** What this phone's poll lists (oldest first, so it collects in order). */
  fun forPhone(list: List<PhoneOutMessage>, phoneId: String): List<PhoneOutMessage> =
      list.filter { it.phoneId == phoneId }.sortedBy { it.atMs }

  fun find(list: List<PhoneOutMessage>, phoneId: String, id: String): PhoneOutMessage? =
      list.firstOrNull { it.id == id && it.phoneId == phoneId }

  /** The poll's `vm` entry: everything the phone needs before it fetches a byte. */
  fun announce(m: PhoneOutMessage): JSONObject = JSONObject().put("i", m.id).put("fn", m.fromName).put("ms", m.durationMs)
      .put("z", m.sealedBytes).put("c", m.chunks).put("a", m.audioOnly).put("at", m.atMs).apply { m.callId?.let { put("ci", it) } }

  fun encode(list: List<PhoneOutMessage>): String = JSONArray(list.map { m ->
    announce(m).put("p", m.phoneId).apply {
      m.laterMs?.let { put("later", it) }
      if (m.uncountedMs > 0) put("off", m.uncountedMs)
    }
  }).toString()

  /** Stored data is validated like wire data: anything malformed is dropped. */
  fun decode(raw: String?): List<PhoneOutMessage> = read(raw).rows

  fun read(raw: String?): SavedRows.Read<PhoneOutMessage> = SavedRows.read(raw, ::entry)

  private fun entry(o: JSONObject): PhoneOutMessage? {
    val id = o.optString("i").takeIf(CallMessageList::isId) ?: return null
    val phone = o.optString("p").takeIf(CallPhoneId::isPhone) ?: return null
    val name = DinnerWire.cleanName(o.optString("fn")) ?: return null
    val ms = (o.opt("ms") as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
    val z = (o.opt("z") as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
    val c = (o.opt("c") as? Number)?.toInt() ?: return null
    if (CallMessageCrypto.chunkCount(CallMessageCrypto.plainLength(z)) != c) return null
    val at = (o.opt("at") as? Number)?.toLong() ?: return null
    return PhoneOutMessage(id, phone, name, ms, z, c, o.optBoolean("a"), at, o.optString("ci").takeIf(CallWire::isCallId),
        (o.opt("later") as? Number)?.toLong(), (o.opt("off") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L)
  }
}

/**
 * The phone outbox on disk: `no_backup/hearthpane_vmsg_phone/<id>.hpt` (transit-sealed, never
 * plaintext) plus an index. Fleet `/fs` can't reach it ([FleetSecretPaths]). Thread-safe.
 */
internal object CallPhoneOutbox {
  private const val TAG = "HearthpaneCallMsg"
  const val DIR = "hearthpane_vmsg_phone"
  private const val INDEX = SealedIndex.NAME
  private const val SEALED = ".hpt"
  private const val PART = ".part"
  private const val ID_BYTES = 8
  private val lock = Any()
  private val index = SealedIndex(SEALED, PhoneOutbox.KEEP_MS, TAG)
  private val random = SecureRandom()
  /** Being sealed right now: their partial files are no leftovers. Under [lock]. */
  private val inflight = HashSet<String>()
  @Volatile private var cache: List<PhoneOutMessage>? = null

  fun dir(c: Context): File = File(c.noBackupFilesDir, DIR).apply { mkdirs() }
  fun file(c: Context, id: String): File? = if (CallMessageList.isId(id)) File(dir(c), id + SEALED) else null

  fun list(c: Context): List<PhoneOutMessage> = synchronized(lock) { loadLocked(c.applicationContext) }

  fun waiting(c: Context, phoneId: String): List<PhoneOutMessage> = PhoneOutbox.forPhone(list(c), phoneId)

  /**
   * Seals [take] for [phone] into the outbox and keeps this Portal's own sent copy. Null on
   * success, else a short reason for the compose screen. Blocking: call off the main thread.
   */
  fun put(context: Context, take: File, phone: CallPeer, durationMs: Long, audioOnly: Boolean, callId: String?): String? = runCatching {
    val c = context.applicationContext
    val key = HouseholdKey.get(c) ?: return "no_household_key"
    if (!CallPhoneId.isPhone(phone.id)) return "no_phone"
    val plain = take.length()
    if (plain <= 0 || plain > CallMessageLimits.MAX_BYTES) return CallMessageRefusal.TOO_LARGE.code
    val sealedBytes = CallMessageCrypto.sealedLength(plain)
    val id = ByteArray(ID_BYTES).also(random::nextBytes).let(HouseholdKey::toHex)
    val now = System.currentTimeMillis()
    val m = PhoneOutMessage(id, phone.id, Calling.selfName(c), durationMs, sealedBytes, CallMessageCrypto.chunkCount(plain), audioOnly, now,
        callId?.takeIf(CallWire::isCallId))
    enqueue(c, key, take, m)?.let { return it.code }
    FileInputStream(take).use { CallMessageStore.keepSent(c, it, plain, id, phone, durationMs, audioOnly, m.callId, now) }
    // A parked background poll from that phone returns now and lists the message.
    CallPhoneMailbox.wake()
    Log.i(TAG, "message ${id.take(4)}… queued for a phone (${sealedBytes / 1024} KiB)")
    null
  }.getOrElse { Log.w(TAG, "phone message not queued: ${it.javaClass.simpleName}"); "store_failed" }

  /** Seals [take] as [m]. Null once it waits here, a refusal, or throws; then nothing of it is left. */
  internal fun enqueue(c: Context, key: ByteArray, take: File, m: PhoneOutMessage): PhoneOutbox.Refusal? {
    synchronized(lock) {
      PhoneOutbox.canQueue(loadLocked(c), m.phoneId, m.sealedBytes, dir(c).usableSpace)?.let { return it }
      inflight.add(m.id)
    }
    val part = File(dir(c), m.id + PART)
    try {
      FileOutputStream(part).use { fos ->
        val out = BufferedOutputStream(fos, CallMessageCrypto.SEALED_CHUNK)
        BufferedInputStream(FileInputStream(take), CallMessageLimits.CHUNK).use { input ->
          CallMessageCrypto.seal(CallMessageCrypto.transitKey(key, m.id), m.id, input, CallMessageCrypto.plainLength(m.sealedBytes), out)
        }
        out.flush()
        fos.fd.sync()
      }
      val sealed = File(dir(c), m.id + SEALED)
      synchronized(lock) {
        // Under the lock, with its row: a prune in between would take it for a leftover.
        if (!part.renameTo(sealed)) throw java.io.IOException("rename failed")
        val waiting = loadLocked(c) + m // before the look: a damaged index is found here
        val look = index.look(dir(c), m.atMs)
        val next = PhoneOutbox.prune(waiting, m.atMs, look.lastMs)
        // The index first: without its row the message would be gone after a restart, and its sender must know.
        if (!write(c, next)) {
          sealed.delete()
          throw java.io.IOException("phone outbox index not saved")
        }
        show(c, next)
        index.looked(dir(c), m.atMs, look, next.maxOfOrNull { it.uncountedMs } ?: 0L, rowsSaved = true)
      }
      return null
    } finally {
      part.delete()
      synchronized(lock) { inflight.remove(m.id) }
    }
  }

  /** The phone confirmed it holds the message: delete ours. */
  fun delivered(c: Context, phoneId: String, id: String): Boolean = synchronized(lock) {
    val app = c.applicationContext
    val list = loadLocked(app)
    val m = PhoneOutbox.find(list, phoneId, id) ?: return false
    file(app, m.id)?.delete()
    index.forgetText(dir(app))
    saveLocked(app, list - m)
    Log.i(TAG, "message ${id.take(4)}… collected by the phone")
    true
  }

  /**
   * Drops expired entries and any file the index doesn't name (or vice versa); see [SealedIndex] for a damaged one.
   * Nothing goes while the clock isn't set: how long a message waited can't be told then.
   */
  fun prune(c: Context, nowMs: Long = System.currentTimeMillis()): Unit = synchronized(lock) {
    if (nowMs < SavedRows.CLOCK_SET_MS) return
    val app = c.applicationContext
    val waiting = loadLocked(app)
    val look = index.look(dir(app), nowMs)
    val kept = PhoneOutbox.prune(waiting, nowMs, look.lastMs).filter { file(app, it.id)?.exists() == true }
    index.sweep(dir(app), kept.map { it.id + SEALED }.toSet(), nowMs, look.uncountedMs) { name ->
      name.endsWith(PART) && name.removeSuffix(PART) in inflight
    }
    saveLocked(app, kept, nowMs, look)
  }

  private fun loadLocked(c: Context): List<PhoneOutMessage> =
      cache ?: index.load(dir(c), { File(dir(c), INDEX).readText() }, PhoneOutbox::read).also { cache = it }

  /** With the ages found at [look], so both are written down or neither is. */
  private fun saveLocked(c: Context, list: List<PhoneOutMessage>, nowMs: Long, look: SealedIndex.Look) {
    val saved = saveLocked(c, list)
    index.looked(dir(c), nowMs, look, list.maxOfOrNull { it.uncountedMs } ?: 0L, saved)
  }

  /** Collected or expired: that counts here even while the index can't be written. */
  private fun saveLocked(c: Context, list: List<PhoneOutMessage>): Boolean {
    show(c, list)
    return write(c, list)
  }

  private fun show(c: Context, list: List<PhoneOutMessage>) {
    val ids = list.mapTo(HashSet()) { it.id }
    cache.orEmpty().filterNot { it.id in ids }.forEach { file(c, it.id)?.delete() }
    cache = list
  }

  private fun write(c: Context, list: List<PhoneOutMessage>): Boolean {
    if (!index.mayWrite(dir(c))) return false
    return runCatching { SealedIndex.replace(File(dir(c), INDEX), PhoneOutbox.encode(list)) }
        .onFailure { Log.w(TAG, "phone outbox index not saved: ${it.javaClass.simpleName}") }.isSuccess
  }
}
