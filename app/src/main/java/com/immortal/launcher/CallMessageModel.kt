/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/**
 * A video message ("Leave a message") stored on this Portal: one it received, or ([outgoing]) the
 * sender's own copy of one it sent. Metadata only: the picture and sound live encrypted in the
 * store's file and are never decrypted to disk.
 */
@Immutable
internal data class CallMessage(
    val id: String,
    /** The other Portal: the sender of a received message, the recipient of an [outgoing] one. */
    val fromId: String,
    val fromName: String,
    val atMs: Long,
    val durationMs: Long,
    /** Size of the encrypted file on disk. */
    val sizeBytes: Long,
    /** Recorded with the camera off: sound only. */
    val audioOnly: Boolean = false,
    val seen: Boolean = false,
    /** Sent from this Portal (its own copy, so Recent can play it back). Always seen. */
    val outgoing: Boolean = false,
    /** The unanswered call this message was left after, when the sender said (links "Missed call · left a message"). */
    val callId: String? = null,
    /** Its first date, while that is ahead of the clock ([SavedRows.dated]). */
    val laterMs: Long? = null,
    /** Part of its age that no running clock measured (a jump, or time switched off): it doesn't count for the 30 days. */
    val uncountedMs: Long = 0L,
)

/** Named limits from the owner-approved mock and the 2a brief. */
internal object CallMessageLimits {
  /** "Up to 2 minutes." */
  const val MAX_DURATION_MS = 120_000L
  /** A message shorter than this is a mis-tap: it goes back to Ready instead of Review. */
  const val MIN_DURATION_MS = 1_000L
  /** 2 min at ~1.6 Mbps is ~25 MB; anything over this is refused before a byte is stored. */
  const val MAX_BYTES = 48L * 1024 * 1024
  const val MAX_STORED = 40
  /** Copies of messages this Portal sent, kept so Recent can play them; the oldest go first. */
  const val MAX_SENT_KEPT = 10
  /** No single room can take over the store. */
  const val MAX_PER_SENDER = 10
  /** A whole upload must arrive within this (a slow drip can't hold an HTTP thread for long). */
  const val UPLOAD_DEADLINE_MS = 120_000L
  /** Refuse a message rather than fill the Portal: keep at least this much free. */
  const val MIN_FREE_BYTES = 200L * 1024 * 1024
  /** Auto-delete after 30 days. */
  const val KEEP_MS = 30L * 24 * 60 * 60_000L
  /** The store looks every few hours; when the clock moved more than this since, it jumped or the Portal was off. */
  const val LOOK_GAP_MS = 24L * 60 * 60_000L
  /** Plaintext bytes per sealed chunk. */
  const val CHUNK = 64 * 1024
}

/** Why a recipient Portal turned a message away (also the route's error codes). */
internal enum class CallMessageRefusal(val code: String) {
  MESSAGES_OFF("messages_off"), TOO_LARGE("too_large"), FULL("full"), NO_SPACE("no_space"), DUPLICATE("duplicate"),
  TOO_LONG("too_long"),
  /** Another message is arriving right now; the sender may try again in a moment. */
  BUSY("busy");

  companion object {
    fun fromCode(code: String?): CallMessageRefusal? = entries.firstOrNull { it.code == code }
  }
}

/** Pure list rules for the recipient store, plus its strict codec (stored data is validated too). */
internal object CallMessageList {
  private val ID = Regex("^[a-f0-9]{16}$")

  /** Message ids are 16 lowercase hex: they name files, so nothing else (no `..`, no `/`) is accepted. */
  fun isId(text: String?): Boolean = text != null && ID.matches(text)

  fun canAccept(list: List<CallMessage>, id: String, plainBytes: Long, durationMs: Long, freeBytes: Long, on: Boolean,
                from: String = "", playing: Set<String> = emptySet(), nowMs: Long = SavedRows.CLOCK_SET_MS): CallMessageRefusal? =
      when {
        !on -> CallMessageRefusal.MESSAGES_OFF
        list.any { it.id == id } -> CallMessageRefusal.DUPLICATE
        plainBytes <= 0 || plainBytes > CallMessageLimits.MAX_BYTES -> CallMessageRefusal.TOO_LARGE
        durationMs <= 0 || durationMs > CallMessageLimits.MAX_DURATION_MS + DURATION_SLACK_MS -> CallMessageRefusal.TOO_LONG
        // Sent copies have their own small budget: they never make this Portal refuse a message.
        makeRoom(list, from, playing, nowMs) == null -> CallMessageRefusal.FULL
        freeBytes - plainBytes < CallMessageLimits.MIN_FREE_BYTES -> CallMessageRefusal.NO_SPACE
        else -> null
      }

  /**
   * The received messages that go so that one more from [from] fits: none while there is room, else the oldest watched
   * ones, of that room for its limit and of all for the whole store's. Null when that isn't enough: one that nobody
   * watched never goes, nor one that is [playing], nor any while the clock isn't set.
   */
  fun makeRoom(list: List<CallMessage>, from: String, playing: Set<String>, nowMs: Long): Set<String>? {
    val received = received(list)
    val watched = if (nowMs < SavedRows.CLOCK_SET_MS) emptyList()
        else received.filter { it.seen && it.id !in playing }.sortedBy { it.atMs }
    val ofRoom = (received.count { it.fromId == from } - CallMessageLimits.MAX_PER_SENDER + 1).coerceAtLeast(0)
    val first = watched.filter { it.fromId == from }.take(ofRoom)
    val ofAll = (received.size - first.size - CallMessageLimits.MAX_STORED + 1).coerceAtLeast(0)
    val more = (watched - first.toSet()).take(ofAll)
    return if (first.size < ofRoom || more.size < ofAll) null else (first + more).mapTo(HashSet()) { it.id }
  }

  /**
   * Newest first; anything older than 30 days drops off (the store deletes its file). The days of one that came while
   * the clock wasn't set yet count from when it is. Over the limit only watched ones go. [lastMs]: the clock at the last
   * look. Nothing gets old by a jump since then, forward or back, and nothing goes while the clock isn't set.
   */
  fun prune(list: List<CallMessage>, nowMs: Long, lastMs: Long? = null): List<CallMessage> {
    if (nowMs < SavedRows.CLOCK_SET_MS) return list.sortedByDescending { it.atMs }
    val fresh = withoutExpired(list, nowMs, lastMs).sortedByDescending { it.atMs }
    val (sent, received) = fresh.partition { it.outgoing }
    val over = (received.size - CallMessageLimits.MAX_STORED).coerceAtLeast(0)
    val cut = received.filter { it.seen }.takeLast(over).toSet()
    val kept = (received.filterNot { it in cut } + sent.take(CallMessageLimits.MAX_SENT_KEPT)).toSet()
    return fresh.filter { it in kept }
  }

  /** Only what the 30 days take, with new ages for the rest: [prune] without its other limits. */
  fun withoutExpired(list: List<CallMessage>, nowMs: Long, lastMs: Long? = null): List<CallMessage> {
    if (nowMs < SavedRows.CLOCK_SET_MS) return list
    return aged(list, nowMs, lastMs).filter { nowMs - it.atMs - it.uncountedMs <= CallMessageLimits.KEEP_MS }
  }

  private fun aged(list: List<CallMessage>, nowMs: Long, lastMs: Long?): List<CallMessage> {
    val jump = SealedIndex.jump(lastMs, nowMs)
    return list.map { m ->
      val (date, uncounted) = SealedIndex.aged(SavedRows.Dated(m.atMs, m.laterMs), m.uncountedMs, jump, nowMs, CallMessageLimits.KEEP_MS)
      m.copy(atMs = date.atMs, laterMs = date.laterMs, uncountedMs = uncounted)
    }
  }

  /** Received messages only: what "Missed & messages", badges and the Home card are about. */
  fun received(list: List<CallMessage>): List<CallMessage> = list.filterNot { it.outgoing }

  fun add(list: List<CallMessage>, m: CallMessage, nowMs: Long, lastMs: Long? = null): List<CallMessage> =
      prune(listOf(m) + list.filterNot { it.id == m.id }, nowMs, lastMs)

  fun unseen(list: List<CallMessage>): Int = list.count { !it.seen && !it.outgoing }

  fun markSeen(list: List<CallMessage>, id: String): List<CallMessage> = list.map { if (it.id == id) it.copy(seen = true) else it }

  fun encode(list: List<CallMessage>): String = JSONArray(list.map { m ->
    JSONObject().put("i", m.id).put("f", m.fromId).put("n", m.fromName).put("t", m.atMs).put("ms", m.durationMs)
        .put("z", m.sizeBytes).put("a", m.audioOnly).put("s", m.seen)
        .apply { if (m.outgoing) put("o", true); m.callId?.let { put("ci", it) }; m.laterMs?.let { put("later", it) }
          if (m.uncountedMs > 0) put("off", m.uncountedMs) }
  }).toString()

  fun decode(raw: String?): List<CallMessage> = read(raw).rows.distinctBy { it.id }

  /** Every message that can be read; a damaged entry costs only itself. */
  fun read(raw: String?): SavedRows.Read<CallMessage> = SavedRows.read(raw, ::entry)

  private fun entry(o: JSONObject): CallMessage? {
    val id = o.optString("i").takeIf(::isId) ?: return null
    val from = o.optString("f").takeIf(DinnerWire::isDeviceId) ?: return null
    val name = DinnerWire.cleanName(o.optString("n")) ?: return null
    val at = (o.opt("t") as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
    val ms = (o.opt("ms") as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
    val size = (o.opt("z") as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
    val outgoing = o.optBoolean("o", false)
    val callId = o.optString("ci").takeIf(CallWire::isCallId)
    return CallMessage(id, from, name, at, ms, size, o.optBoolean("a", false), outgoing || o.optBoolean("s", false), outgoing, callId,
        (o.opt("later") as? Number)?.toLong(), (o.opt("off") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L)
  }

  /** MediaRecorder's own 2:00 cap can overshoot by a frame or two. */
  private const val DURATION_SLACK_MS = 2_000L
}
