/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** How a camera frame is turned upright. The camera is fixed to the Portal, so an upright Mini turns it with it. Pure. */
internal object RoomLookTurn {
  private const val QUARTER = 90
  private const val FULL = 360
  private const val THREE_QUARTERS = 270

  /**
   * Degrees clockwise that make the camera's frame upright. Lying down it already is. Upright, it follows the way the
   * Mini was turned: [display] is `Display.getRotation()`, in quarter turns. Without a turn to go by, the first one
   * Who's there? tries.
   */
  fun picture(portrait: Boolean, display: Int): Int = when {
    !portrait -> 0
    display == 1 -> QUARTER
    else -> THREE_QUARTERS
  }

  /** The live preview is mirrored by Android, so it turns the other way round. */
  fun preview(portrait: Boolean, display: Int): Int = (FULL - picture(portrait, display)) % FULL

  /** An NV21 picture turned [degrees] clockwise, always as a new array so both can be wiped on their own. */
  fun nv21(src: ByteArray, width: Int, height: Int, degrees: Int): ByteArray {
    require(degrees in 0 until FULL && degrees % QUARTER == 0) { "not a quarter turn" }
    require(src.size == width * height * 3 / 2) { "bad picture size" }
    if (degrees == 0) return src.copyOf()
    val out = ByteArray(src.size)
    turn(src, out, Plane(0, width, height, 1), degrees)
    turn(src, out, Plane(width * height, width / 2, height / 2, 2), degrees)
    return out
  }

  /** One plane: where it starts, its size in points, and the bytes of a point (NV21 keeps V and U together). */
  private class Plane(val start: Int, val width: Int, val height: Int, val size: Int)

  private fun turn(src: ByteArray, out: ByteArray, p: Plane, degrees: Int) {
    val outWidth = if (degrees == 2 * QUARTER) p.width else p.height
    for (y in 0 until p.height) for (x in 0 until p.width) {
      val point = when (degrees) {
        QUARTER -> x * outWidth + (p.height - 1 - y)
        THREE_QUARTERS -> (p.width - 1 - x) * outWidth + y
        else -> (p.height - 1 - y) * outWidth + (p.width - 1 - x)
      }
      val from = p.start + (y * p.width + x) * p.size
      val to = p.start + point * p.size
      for (b in 0 until p.size) out[to + b] = src[from + b]
    }
  }
}
