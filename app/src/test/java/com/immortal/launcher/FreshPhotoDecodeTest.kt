/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito

/** A photo just shared from a phone, as Home's photo card reads it. */
class FreshPhotoDecodeTest {
  /** Where the matrix puts the decoded picture's top-left and top-right corners, and how big the result is. */
  private data class Placed(val topLeft: Pair<Int, Int>, val topRight: Pair<Int, Int>, val width: Int, val height: Int)

  private fun placed(width: Int, height: Int, orientation: Int): Placed {
    val m: FloatArray = FreshPhotoPlan.matrix(width, height, orientation) ?: floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    val corners: List<Pair<Float, Float>> = listOf(0 to 0, width to 0, width to height, 0 to height)
        .map { (x, y) -> (m[0] * x + m[1] * y) to (m[3] * x + m[4] * y) }
    // Bitmap.createBitmap moves the turned picture back to 0,0.
    val left = corners.minOf { it.first }
    val top = corners.minOf { it.second }
    fun at(corner: Pair<Float, Float>): Pair<Int, Int> =
        (corner.first - left).roundToInt() to (corner.second - top).roundToInt()
    return Placed(at(corners[0]), at(corners[1]),
        (corners.maxOf { it.first } - left).roundToInt(), (corners.maxOf { it.second } - top).roundToInt())
  }

  @Test fun everyTurnMarkEndsUprightAtTheSmallSize() {
    val w = 1280
    val h = 960
    val expected = listOf(
        Placed(0 to 0, w to 0, w, h),
        Placed(w to 0, 0 to 0, w, h),
        Placed(w to h, 0 to h, w, h),
        Placed(0 to h, w to h, w, h),
        Placed(0 to 0, 0 to w, h, w),
        Placed(h to 0, h to w, h, w),
        Placed(h to w, h to 0, h, w),
        Placed(0 to w, 0 to 0, h, w))
    expected.forEachIndexed { index, place -> assertEquals("orientation ${index + 1}", place, placed(2016, 1512, index + 1)) }
  }

  @Test fun theLongEdgeIsNeverMoreThanTwelveEighty() {
    // The photo's long edge, and how much of it the decoder skips.
    listOf(1280 to 1, 1281 to 1, 2559 to 1, 2560 to 2, 4032 to 2, 8064 to 4).forEach { (edge, sample) ->
      assertEquals("$edge", sample, FreshPhotoPlan.sampleSize(edge, edge * 3 / 4))
      assertEquals("$edge upright", sample, FreshPhotoPlan.sampleSize(edge * 3 / 4, edge))
      assertEquals("$edge", 1280, placed(edge / sample, edge / sample * 3 / 4, 1).width)
      assertEquals("$edge turned", 1280, placed(edge / sample, edge / sample * 3 / 4, 6).height)
    }
  }

  @Test fun aSmallUprightPhotoIsLeftAloneAndNeverEnlarged() {
    assertNull(FreshPhotoPlan.matrix(1280, 960, 1))
    assertNull(FreshPhotoPlan.matrix(640, 480, 1))
    assertEquals(Placed(480 to 0, 480 to 640, 480, 640), placed(640, 480, 6))
  }

  @Test fun anUnknownTurnMarkDoesNotTurn() {
    listOf(-1, 0, 9).forEach {
      assertNull(FreshPhotoPlan.matrix(1280, 960, it))
      assertEquals(placed(2016, 1512, 1), placed(2016, 1512, it))
    }
  }

  @Test fun aSidewaysPhotoIsTurnedAndTheFirstPictureFreed() {
    val rig = Rig(width = 4032, height = 3024, orientation = { 6 })
    assertSame(rig.turned, rig.decode())
    assertEquals(2, rig.sample)
    assertArrayEquals(FreshPhotoPlan.matrix(2016, 1512, 6), rig.matrix, 0f)
    Mockito.verify(rig.raw).recycle()
    Mockito.verify(rig.turned, Mockito.never()).recycle()
  }

  @Test fun aPhotoThatNeedsNothingIsNotFreed() {
    val rig = Rig(width = 1280, height = 960, orientation = { 1 })
    assertSame(rig.raw, rig.decode())
    Mockito.verify(rig.raw, Mockito.never()).recycle()
  }

  @Test fun aDamagedTurnMarkShowsThePhotoAsDecoded() {
    val rig = Rig(width = 1280, height = 960, orientation = { throw IllegalStateException("damaged") })
    assertSame(rig.raw, rig.decode())
  }

  @Test fun aDamagedFileShowsNothing() {
    val rig = Rig(width = -1, height = -1, orientation = { 1 })
    assertNull(rig.decode())
    assertNull("only its size was asked for", rig.sample)
  }

  @Test fun withoutMemoryForTheTurnNothingIsShownAndTheFirstPictureIsFreed() {
    val rig = Rig(width = 4032, height = 3024, orientation = { 6 }, turn = { throw OutOfMemoryError("test") })
    assertNull(rig.decode())
    assertNotNull(rig.sample)
    Mockito.verify(rig.raw).recycle()
  }

  /** The real decoder; only Android's own picture classes are replaced. */
  private class Rig(private val width: Int, private val height: Int, private val orientation: () -> Int,
      private val turn: (() -> Unit)? = null) {
    val raw: Bitmap = Mockito.mock(Bitmap::class.java)
    val turned: Bitmap = Mockito.mock(Bitmap::class.java)
    var sample: Int? = null
    var matrix: FloatArray? = null

    init {
      Mockito.`when`(raw.width).thenAnswer { width / (sample ?: 1) }
      Mockito.`when`(raw.height).thenAnswer { height / (sample ?: 1) }
    }

    fun decode(): Bitmap? =
        Mockito.mockStatic(android.util.Log::class.java).use {
          Mockito.mockConstruction(BitmapFactory.Options::class.java).use {
            Mockito.mockConstruction(Matrix::class.java) { made, _ ->
              Mockito.doAnswer { call -> matrix = call.getArgument<FloatArray>(0); null }
                  .`when`(made).setValues(Mockito.any(FloatArray::class.java))
            }.use {
              Mockito.mockConstruction(ExifInterface::class.java) { exif, _ ->
                Mockito.`when`(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL))
                    .thenAnswer { orientation() }
              }.use { withPictures { decodeFreshPhoto("photo.jpg") } }
            }
          }
        }

    private fun withPictures(read: () -> Bitmap?): Bitmap? =
        Mockito.mockStatic(BitmapFactory::class.java).use { factory ->
          factory.`when`<Bitmap> {
            BitmapFactory.decodeFile(Mockito.anyString(), Mockito.any(BitmapFactory.Options::class.java))
          }.thenAnswer { call -> picture(call.getArgument<BitmapFactory.Options>(1)) }
          Mockito.mockStatic(Bitmap::class.java).use { bitmaps ->
            bitmaps.`when`<Bitmap> {
              Bitmap.createBitmap(Mockito.any(Bitmap::class.java), Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt(),
                  Mockito.anyInt(), Mockito.any(Matrix::class.java), Mockito.anyBoolean())
            }.thenAnswer { turn?.invoke(); turned }
            read()
          }
        }

    private fun picture(options: BitmapFactory.Options): Bitmap? {
      if (options.inJustDecodeBounds) {
        options.outWidth = width
        options.outHeight = height
        return null
      }
      sample = options.inSampleSize
      return raw
    }
  }
}
