/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject

/**
 * One critical overlay (a real Control Center alert, a doorbell card) that must outlive its window
 * host. The overlays are `TYPE_ACCESSIBILITY_OVERLAY` windows of [BarWatchService], and Android 10
 * unbinds every accessibility service whenever a UiAutomation client runs (`uiautomator dump`,
 * capture tooling), on `adb install -r`, and on some system rebinds. The system then removes the
 * windows. The alert itself is still current, so the hold keeps it: [hostLost] parks it, [hostReady]
 * hands it back with its own deadline (the time it was unbound counts), and a dismissal, expiry or
 * newer alert while it is parked applies as if it were showing. Pure and immutable; owners keep the
 * value on the main thread.
 */
internal data class OverlayHold<T>(val held: Held<T>? = null, val hostUp: Boolean = false, val replaced: List<Held<T>> = emptyList(),
    /** How many more were pushed away than [replaced] keeps. */
    val more: Int = 0) {
  /**
   * [cameMs] is set for a card that must be seen although a call has the screen; [behindCall] while it waits for that.
   * Then its time doesn't run out. [replaced]: cards a newer one pushed away while they waited so.
   */
  data class Held<T>(val id: String, val payload: T, val deadlineMs: Long, val cameMs: Long? = null, val behindCall: Boolean = false)

  /** On screen now (held and the host is up). */
  val shown: Boolean get() = held != null && hostUp

  /** Parked: held while the host is away, waiting for [hostReady]. */
  val pending: Boolean get() = held != null && !hostUp

  /** [id] replaces whatever is held, showing or parked. Admission (severity order) is the caller's rule. */
  fun offer(id: String, payload: T, deadlineMs: Long, cameMs: Long? = null): OverlayHold<T> = copy(
      held = Held(id, payload, deadlineMs, cameMs),
      replaced = if (held?.behindCall == true) (replaced + held).takeLast(MAX_REPLACED) else replaced,
      more = if (held?.behindCall == true && replaced.size == MAX_REPLACED) more + 1 else more)

  /** It waits, off the screen. [call]: for a call, so its time is kept; behind an alarm the ring page names it instead. */
  fun waiting(call: Boolean): OverlayHold<T> =
      if (call && held?.cameMs != null && !held.behindCall) copy(held = held.copy(behindCall = true)) else this

  /** What the free screen shows: [hold]'s card for [SEEN_MS] at least, and [late], oldest first, and [more] as a note. */
  data class Free<T>(val hold: OverlayHold<T>, val late: List<T>, val more: Int)

  /** The screen is free again. A card that waited for a call comes back, or is [late][Free.late] when it is no news any more. */
  fun free(nowMs: Long): Free<T> {
    val waited = held?.takeIf { it.behindCall }
    val old = waited?.takeIf { nowMs > (it.cameMs ?: nowMs) + WAIT_MS }
    val next = when {
      waited == null -> held
      old != null -> null
      else -> waited.copy(deadlineMs = maxOf(waited.deadlineMs, nowMs + SEEN_MS), behindCall = false)
    }
    return Free(copy(held = next, replaced = emptyList(), more = 0), (replaced + listOfNotNull(old)).map { it.payload }, more)
  }

  /** Dismissed (by the user, or by another room). [id] null: whatever is held; a different id: unchanged. */
  fun dismiss(id: String? = null): OverlayHold<T> = if (held != null && (id == null || id == held.id)) copy(held = null) else this

  /** Its time is up, shown or parked. */
  fun expire(nowMs: Long): OverlayHold<T> = if (held != null && !held.behindCall && nowMs >= held.deadlineMs) copy(held = null) else this

  /** The host went away: the window is gone, the alert stays. */
  fun hostLost(): OverlayHold<T> = copy(hostUp = false)

  /** The host is back: the held alert (if still in time) is shown again; see [remainingMs]. */
  fun hostReady(nowMs: Long): OverlayHold<T> = copy(hostUp = true).expire(nowMs)

  /** What is left of the held alert's time, or null when nothing is held or it is over. */
  fun remainingMs(nowMs: Long): Long? = held?.let { h ->
    (h.deadlineMs - nowMs).let { if (h.behindCall) it.coerceAtLeast(LOOK_AGAIN_MS) else it }.takeIf { it > 0 }
  }

  companion object {
    /** A card that waited for a call is shown at least this long afterwards. */
    const val SEEN_MS = 15_000L
    /** One that came longer ago than this is no news any more: it is told with its time instead. */
    const val WAIT_MS = 3 * 60_000L
    /** Behind a call there is no end to wait for; its timer only looks again. */
    private const val LOOK_AGAIN_MS = 60_000L
    private const val MAX_REPLACED = 5
  }
}

/**
 * The on-disk form of a held overlay, so an app update (`adb install -r` kills the process) doesn't
 * drop a takeover that was up: the restarted process restores it and re-shows it when the host binds.
 * Deadlines are `elapsedRealtime`, so a record from an earlier boot is refused (boot count, and an
 * uptime that went backwards). The payload is the owner's own JSON, validated by the owner on decode.
 */
internal object OverlayHoldRecord {
  /** `Settings.Global.BOOT_COUNT` couldn't be read. Two unknowns never match, so such a record is never restored. */
  const val UNKNOWN_BOOT = -1
  private const val MAX_ID = 200

  data class Restored(val id: String, val payload: JSONObject, val deadlineMs: Long, val cameMs: Long? = null,
      val behindCall: Boolean = false)

  fun encode(held: OverlayHold.Held<JSONObject>, nowMs: Long, bootCount: Int): JSONObject = JSONObject()
      .put("id", held.id).put("payload", held.payload).put("deadline", held.deadlineMs).put("saved", nowMs).put("boot", bootCount)
      .apply { held.cameMs?.let { put("came", it).put("call", held.behindCall) } }

  fun decode(o: JSONObject?, nowMs: Long, bootCount: Int): Restored? {
    if (o == null || bootCount == UNKNOWN_BOOT || o.optInt("boot", UNKNOWN_BOOT) != bootCount) return null
    if (nowMs < o.optLong("saved", Long.MAX_VALUE)) return null // uptime went backwards: another boot
    val id = o.optString("id").takeIf { it.isNotBlank() && it.length <= MAX_ID } ?: return null
    val payload = o.optJSONObject("payload") ?: return null
    val came = if (o.has("came")) o.optLong("came") else null
    val behindCall = came != null && o.optBoolean("call")
    val deadline = o.optLong("deadline", 0L).takeIf { it > nowMs || behindCall } ?: return null // nobody has seen that one yet
    return Restored(id, payload, deadline, came, behindCall)
  }
}
