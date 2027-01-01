/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Messages from Home Assistant waiting for a critical takeover to end. They exist nowhere else on the Portal, so they
 * are kept as long as a takeover can last and shown one after another. Pure and immutable; [NotificationOverlay] keeps
 * it on the main thread.
 */
internal data class NotifyWaiting(val items: List<Item> = emptyList()) {
  /** [late]: it has waited, so a newer message only interrupts it. [behindMs]: how long a takeover held it back. */
  /** [keep]: has its whole time once it is on the screen; a newer message waits for that. */
  data class Item(val spec: NotifyPayload, val onTap: (() -> Unit)?, val offeredMs: Long, val late: Boolean = false,
      val behindMs: Long = 0L, val keep: Boolean = false) {
    /** Stays until somebody taps it. */
    val sticky: Boolean get() = spec.durationSec <= 0

    fun fresh(nowMs: Long): Boolean = (nowMs - offeredMs).let { it < MAX_AGE_MS && it - behindMs < MAX_WAIT_MS }
  }

  data class Next(val item: Item?, val rest: NotifyWaiting, val expired: Int)

  /** The queue with [item], oldest first, and how many had to go: timed messages before those that need a tap. */
  fun add(item: Item): Pair<NotifyWaiting, Int> {
    val all = (items + item.copy(late = true)).sortedBy { it.offeredMs }
    val excess = (all.size - MAX).coerceAtLeast(0)
    val dropped = all.sortedBy { it.sticky }.take(excess)
    return NotifyWaiting(all.filterNot { a -> dropped.any { it === a } }) to excess
  }

  /** A takeover (or several in a row) that began at [sinceMs] is over: that time isn't held against the messages. */
  fun held(sinceMs: Long, nowMs: Long) =
      NotifyWaiting(items.map { it.copy(behindMs = it.behindMs + (nowMs - maxOf(sinceMs, it.offeredMs)).coerceAtLeast(0L)) })

  /** The next message at [nowMs]. One that needs a tap comes last, or it would hold up the rest. */
  fun next(nowMs: Long): Next {
    val fresh = items.filter { it.sticky || it.fresh(nowMs) }
    val item = fresh.firstOrNull { !it.sticky } ?: fresh.firstOrNull()
    return Next(item, NotifyWaiting(fresh.filterNot { it === item }), items.size - fresh.size)
  }

  companion object {
    const val MAX = 6
    /** Not counting takeovers; older news would only confuse. */
    const val MAX_WAIT_MS = 15 * 60_000L
    /** Counting everything: several takeovers can follow one another. */
    const val MAX_AGE_MS = 60 * 60_000L
  }
}
