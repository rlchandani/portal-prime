/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Info banners ("Washer is done") waiting for the banner slot. Two that finished together used to replace each other,
 * so the first was gone before anyone read it. Warnings and criticals never wait, since they can stop being true.
 * Pure and immutable; [ControlCenterBanners] keeps it on the main thread.
 */
internal data class CcBannerQueue(val waiting: List<Item> = emptyList()) {
  data class Item(val alert: CcAlert, val offeredMs: Long)

  fun add(item: Item): CcBannerQueue =
      copy(waiting = (waiting.filterNot { it.alert.id == item.alert.id } + item).takeLast(MAX))

  /** The next banner still worth showing at [nowMs], and the queue without it (or anything too old). */
  fun next(nowMs: Long): Pair<Item?, CcBannerQueue> {
    val fresh = waiting.filter { nowMs - it.offeredMs < MAX_WAIT_MS }
    return fresh.firstOrNull() to CcBannerQueue(fresh.drop(1))
  }

  companion object {
    const val MAX = 4
    /** Longer than a full queue takes to show, shorter than a takeover: old news stays in Alerts only. */
    const val MAX_WAIT_MS = 120_000L

    /** An info alert waits while a real alert (never a preview) holds the slot. */
    fun waits(showing: CcBannerSlot.Showing?, alert: CcAlert): Boolean =
        alert.severity == CcSeverity.INFO && showing != null && !showing.preview
  }
}
