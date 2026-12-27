/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.YuvImage
import java.io.ByteArrayOutputStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Runs [block], then [wipe], however it ends. Also when it is cancelled before it starts, where a `finally` inside it
 * would never run.
 */
internal fun CoroutineScope.launchThenWipe(context: CoroutineContext, wipe: () -> Unit, block: suspend CoroutineScope.() -> Unit): Job =
    launch(context, block = block).also { job -> job.invokeOnCompletion { wipe() } }

/** Compresses an NV21 frame. The Android one is [RoomLookJpeg]; tests use a fake. */
internal fun interface RoomLookEncoder {
  fun encode(nv21: ByteArray, width: Int, height: Int, quality: Int): ByteArray?
}

/**
 * One picture of the room, in memory only: a small JPEG made here from a camera frame, without metadata and at most
 * [MAX_BYTES]. [RoomLookSender] wipes it as soon as it is done with it.
 */
internal class RoomLookPicture private constructor(private var jpeg: ByteArray?) {
  @Synchronized fun bytes(): ByteArray? = jpeg

  @Synchronized
  fun wipe() {
    jpeg?.fill(0)
    jpeg = null
  }

  override fun toString(): String = "RoomLookPicture(hidden)"

  companion object {
    const val MAX_BYTES = 200 * 1024
    private const val HALF_TURN = 180
    /** Best first; the first one that fits is sent. */
    val QUALITIES = listOf(80, 65, 50, 35)

    /**
     * Null when the frame can't be compressed to [MAX_BYTES]. [turn] is how far it must turn clockwise to be upright
     * ([RoomLookTurn.picture]). The working copies of the frame and every try are wiped.
     */
    fun from(frame: YuvFrame, turn: Int = 0, encoder: RoomLookEncoder = RoomLookJpeg): RoomLookPicture? {
      val raw = nv21(frame)
      try {
        val nv21 = RoomLookTurn.nv21(raw, frame.width, frame.height, turn)
        try {
          val sideways = turn % HALF_TURN != 0
          val width = if (sideways) frame.height else frame.width
          val height = if (sideways) frame.width else frame.height
          return QUALITIES.firstNotNullOfOrNull { q -> encoder.encode(nv21, width, height, q)?.let { cleaned(it) } }
        } finally {
          nv21.fill(0)
        }
      } finally {
        raw.fill(0)
      }
    }

    /** A picture from JPEG bytes, stripped of metadata; null when it is too big or not a JPEG. */
    fun of(jpeg: ByteArray): RoomLookPicture? {
      val clean = JpegMetadata.without(jpeg) ?: return null
      if (clean.size <= MAX_BYTES) return RoomLookPicture(clean)
      clean.fill(0)
      return null
    }

    private fun cleaned(encoded: ByteArray): RoomLookPicture? = try { of(encoded) } finally { encoded.fill(0) }

    /** The camera's three planes, with their padding, as tight NV21: all Y, then V and U in turns. */
    fun nv21(f: YuvFrame): ByteArray {
      require(f.width % 2 == 0 && f.height % 2 == 0) { "odd frame size" }
      val ySize = f.width * f.height
      val out = ByteArray(ySize + ySize / 2)
      for (row in 0 until f.height) System.arraycopy(f.y, row * f.yRowStride, out, row * f.width, f.width)
      var o = ySize
      for (row in 0 until f.height / 2) for (col in 0 until f.width / 2) {
        val i = row * f.uvRowStride + col * f.uvPixelStride
        out[o++] = f.v[i]
        out[o++] = f.u[i]
      }
      return out
    }
  }
}

/** A buffer that can be wiped. Give it enough [size]: when it has to grow, the old array is left as it is. */
internal class WipedStream(size: Int) : ByteArrayOutputStream(size) {
  /** What was written, as a copy; the buffer itself is zeroes from now on. */
  @Synchronized fun take(): ByteArray = toByteArray().also { wipe() }

  @Synchronized fun wipe() {
    buf.fill(0)
    count = 0
  }

  internal fun isBlank(): Boolean = buf.all { it == 0.toByte() }
}

/** Removes everything a JPEG can carry besides the picture: EXIF, colour profiles, maker data, comments, a tail. Pure. */
internal object JpegMetadata {
  private const val PREFIX = 0xFF
  private const val START = 0xD8
  private const val END = 0xD9
  private const val SCAN = 0xDA
  private const val COMMENT = 0xFE
  /** APP1 to APP15. APP0 stays: it is the plain JFIF header. */
  private val APP_DATA = 0xE1..0xEF
  /** Markers without a length; none belongs between the start and the scan. */
  private val BARE = 0xD0..0xD9

  /** The cleaned copy, or null when [jpeg] isn't a complete single-scan JPEG. */
  fun without(jpeg: ByteArray): ByteArray? {
    if (jpeg.size < 4 || at(jpeg, 0) != PREFIX || at(jpeg, 1) != START) return null
    val out = WipedStream(jpeg.size)
    return try { copyWanted(jpeg, out) } finally { out.wipe() }
  }

  private fun copyWanted(jpeg: ByteArray, out: WipedStream): ByteArray? {
    out.write(jpeg, 0, 2)
    var i = 2
    while (i + 4 <= jpeg.size) {
      val marker = at(jpeg, i + 1)
      if (at(jpeg, i) != PREFIX || marker in BARE) return null
      val end = i + 2 + (at(jpeg, i + 2) shl 8) + at(jpeg, i + 3)
      if (end < i + 4 || end > jpeg.size) return null
      if (marker !in APP_DATA && marker != COMMENT) out.write(jpeg, i, end - i)
      if (marker == SCAN) {
        val last = scanEnd(jpeg, end) ?: return null
        out.write(jpeg, end, last - end)
        return out.toByteArray()
      }
      i = end
    }
    return null
  }

  /** Just past the end marker. Inside scan data an FF byte is always followed by 00 or a restart marker. */
  private fun scanEnd(jpeg: ByteArray, from: Int): Int? =
      (from until jpeg.size - 1).firstOrNull { at(jpeg, it) == PREFIX && at(jpeg, it + 1) == END }?.let { it + 2 }

  private fun at(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
}

/** The Android compressor. */
internal object RoomLookJpeg : RoomLookEncoder {
  override fun encode(nv21: ByteArray, width: Int, height: Int, quality: Int): ByteArray? {
    val out = WipedStream(nv21.size) // the raw frame's size: its JPEG is always smaller at these qualities
    try {
      val done = YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), quality, out)
      return if (done) out.take() else null
    } finally {
      out.wipe()
    }
  }
}

/** The "No current picture" card, sent so Home Assistant doesn't go on showing the room. */
internal object RoomLookCard {
  private const val TEXT = "No current picture"
  private const val TEXT_SIZE = 40f
  private const val QUALITY = 80

  fun render(): ByteArray? {
    val bitmap = Bitmap.createBitmap(WhosThereCamera.WIDTH, WhosThereCamera.HEIGHT, Bitmap.Config.ARGB_8888)
    try {
      val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.LTGRAY; textSize = TEXT_SIZE; textAlign = Paint.Align.CENTER }
      Canvas(bitmap).apply {
        drawColor(Color.BLACK)
        drawText(TEXT, bitmap.width / 2f, bitmap.height / 2f, paint)
      }
      val out = ByteArrayOutputStream()
      return if (bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) out.toByteArray() else null
    } finally {
      bitmap.recycle()
    }
  }
}
