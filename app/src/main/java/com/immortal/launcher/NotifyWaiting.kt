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
  /** [late]: it has waited, so a newer message only interrupts it. */
  data class Item(val spec: NotifyPayload, val onTap: (() -> Unit)?, val offeredMs: Long, val late: Boolean = false) {
    /** Stays until somebody taps it. */
    val sticky: Boolean get() = spec.durationSec <= 0
  }

  data class Next(val item: Item?, val rest: NotifyWaiting, val expired: Int)

  /** The queue with [item], oldest first, and how many had to go: timed messages before those that need a tap. */
  fun add(item: Item): Pair<NotifyWaiting, Int> {
    val all = (items + item.copy(late = true)).sortedBy { it.offeredMs }
    val excess = (all.size - MAX).coerceAtLeast(0)
    val dropped = all.sortedBy { it.sticky }.take(excess)
    return NotifyWaiting(all.filterNot { a -> dropped.any { it === a } }) to excess
  }

  /** The next message at [nowMs]. One that needs a tap comes last, or it would hold up the rest. */
  fun next(nowMs: Long): Next {
    val fresh = items.filter { it.sticky || nowMs - it.offeredMs < MAX_WAIT_MS }
    val item = fresh.firstOrNull { !it.sticky } ?: fresh.firstOrNull()
    return Next(item, NotifyWaiting(fresh.filterNot { it === item }), items.size - fresh.size)
  }

  companion object {
    const val MAX = 6
    /** Longer than one takeover lasts; older news would only confuse. */
    const val MAX_WAIT_MS = 15 * 60_000L
  }
}
