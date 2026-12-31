/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** Room that Up next leaves free for what lies over the page. Pure. */
internal object MusicQueueRoom {
  private const val GAP_DP = 8f

  /**
   * Free space (dp) at the end of every row. On the small Portal held sideways only one song is in sight, right beside
   * the Jarvis button, which would cover the song's menu. Upright and on the large Portal there are rows above it.
   */
  fun besideJarvis(layout: LayoutClass): Float =
      if (!layout.compact || layout.compactPortrait) 0f
      else (JarvisOrbView.TAP_REACH_DP + GAP_DP - MusicStageGeometry.COMPACT.pad).coerceAtLeast(0f)

  /**
   * How far (px) the list moves up when its height goes from [before] to [now] for a message under it: the one song in
   * sight at the top then stays there. A list somebody has scrolled isn't moved.
   */
  fun moveForMessage(before: Int, now: Int, atTop: Boolean): Int = if (atTop && now in 1 until before) before - now else 0
}
