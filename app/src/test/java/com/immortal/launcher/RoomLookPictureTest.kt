/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picture itself: how the frame is packed, the size cap, and that no metadata leaves the Portal. */
class RoomLookPictureTest {
  private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

  /** A segment: FF, [marker], its length and [content]. */
  private fun segment(marker: Int, content: ByteArray): ByteArray =
      bytes(0xFF, marker, (content.size + 2) shr 8, (content.size + 2) and 0xFF) + content

  private val start = bytes(0xFF, 0xD8)
  private val header = segment(0xE0, "JFIF".toByteArray())
  private val table = segment(0xDB, bytes(1, 2, 3))
  private val scan = segment(0xDA, bytes(4, 5)) + bytes(9, 0xFF, 0x00, 8, 0xFF, 0xD0, 7)
  private val end = bytes(0xFF, 0xD9)
  private val plain = start + header + table + scan + end

  @Test fun aPlainJpegIsUnchanged() = assertArrayEquals(plain, JpegMetadata.without(plain))

  @Test fun metadataCommentsAndTheTailAreRemoved() {
    val exif = segment(0xE1, "Exif: a place and a time".toByteArray())
    val profile = segment(0xE2, "ICC_PROFILE".toByteArray())
    val comment = segment(0xFE, "made by".toByteArray())
    val full = start + header + exif + profile + table + comment + scan + end + "tail".toByteArray()
    assertArrayEquals(plain, JpegMetadata.without(full))
  }

  @Test fun anythingThatIsNotAWholeJpegIsRefused() {
    listOf(ByteArray(0), bytes(0xFF, 0xD8), "PNG and more".toByteArray(), start + header + table, start + header + table + scan,
        start + bytes(0xFF, 0xDB, 0xFF, 0xFF, 1), start + bytes(0xFF, 0xDB, 0, 1, 1), start + bytes(0x00, 0xDB, 0, 3, 1),
        start + end + end).forEach { assertNull(JpegMetadata.without(it)) }
  }

  // --- size ---------------------------------------------------------------------------------------

  private val frame = YuvFrame(4, 2, ByteArray(8), 4, ByteArray(2), ByteArray(2), 2, 1, 0L)

  private fun jpegOf(size: Int) = start + table + scan + ByteArray(size - (start + table + scan + end).size) { 1 } + end

  @Test fun aTurnedPictureIsTallAndItsFrameIsWiped() {
    var copy = ByteArray(0)
    val picture = RoomLookPicture.from(YuvFrame(4, 2, ByteArray(8) { 9 }, 4, ByteArray(2) { 9 }, ByteArray(2) { 9 }, 2, 1, 0L),
        turn = 270) { nv21, w, h, _ ->
      copy = nv21
      assertEquals(2, w)
      assertEquals(4, h)
      plain.copyOf()
    }
    assertNotNull(picture)
    assertTrue(copy.isNotEmpty() && copy.all { it == 0.toByte() })
  }

  /** Holds everything back until [run]. */
  private class Queue : CoroutineDispatcher() {
    private val tasks = mutableListOf<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { tasks += block }
    fun run() { while (tasks.isNotEmpty()) tasks.removeAt(0).run() }
  }

  @Test fun aFrameIsWipedEvenWhenItsWorkNeverStarts() {
    val queue = Queue()
    var worked = 0
    var wiped = 0
    val scope = CoroutineScope(Job())
    scope.launchThenWipe(queue, { wiped++ }) { worked++ }
    scope.cancel()
    queue.run()
    assertEquals("cancelled while it waited", listOf(0, 1), listOf(worked, wiped))
    scope.launchThenWipe(queue, { wiped++ }) { worked++ }
    queue.run()
    assertEquals("cancelled before", listOf(0, 2), listOf(worked, wiped))
    CoroutineScope(Job()).launchThenWipe(queue, { assertEquals(1, worked); wiped++ }) { worked++ }
    queue.run()
    assertEquals("and after the work", listOf(1, 3), listOf(worked, wiped))
  }

  @Test fun theBestQualityThatFitsIsUsed() {
    val tried = mutableListOf<Int>()
    val picture = RoomLookPicture.from(frame) { _, w, h, q ->
      tried += q
      assertEquals(4, w)
      assertEquals(2, h)
      jpegOf(if (q > 50) RoomLookPicture.MAX_BYTES + 1 else RoomLookPicture.MAX_BYTES)
    }
    assertEquals(listOf(80, 65, 50), tried)
    assertEquals(RoomLookPicture.MAX_BYTES, picture?.bytes()?.size)
  }

  @Test fun aPictureThatNeverFitsIsNotMade() {
    assertNull(RoomLookPicture.from(frame) { _, _, _, _ -> jpegOf(RoomLookPicture.MAX_BYTES + 1) })
    assertNull(RoomLookPicture.from(frame) { _, _, _, _ -> null })
  }

  @Test fun theFrameCopyAndThePictureAreWiped() {
    var copy: ByteArray? = null
    val bright = YuvFrame(4, 2, ByteArray(8) { 99 }, 4, ByteArray(2) { 99 }, ByteArray(2) { 99 }, 2, 1, 0L)
    val picture = RoomLookPicture.from(bright) { nv21, _, _, _ -> copy = nv21; plain.copyOf() }
    assertTrue(copy!!.all { it == 0.toByte() })
    val held = picture!!.bytes()
    assertNotNull(held)
    picture.wipe()
    assertNull(picture.bytes())
    assertTrue(held!!.all { it == 0.toByte() })
    assertTrue("hidden" in picture.toString())
  }

  @Test fun whatTheEncoderMadeIsWipedToo() {
    val made = mutableListOf<ByteArray>()
    val picture = RoomLookPicture.from(frame) { _, _, _, q ->
      jpegOf(if (q > 65) RoomLookPicture.MAX_BYTES + 1 else 500).also { made += it }
    }
    assertEquals(2, made.size)
    assertTrue(made.all { jpeg -> jpeg.all { it == 0.toByte() } })
    assertTrue("the picture itself is a copy", picture!!.bytes()!!.any { it != 0.toByte() })
  }

  @Test fun aTakenBufferIsBlank() {
    val out = WipedStream(8)
    out.write(bytes(1, 2, 3), 0, 3)
    assertArrayEquals(bytes(1, 2, 3), out.take())
    assertTrue(out.isBlank())
    assertEquals(0, out.size())
  }

  // --- packing --------------------------------------------------------------------------------------

  @Test fun paddedInterleavedPlanesBecomeTightNv21() {
    val y = bytes(1, 2, 3, 4, 0, 0, 5, 6, 7, 8) // rows of 6, the last one without its padding
    val u = bytes(20, 0, 21)
    val v = bytes(30, 0, 31)
    val f = YuvFrame(4, 2, y, 6, u, v, 6, 2, 0L)
    assertArrayEquals(bytes(1, 2, 3, 4, 5, 6, 7, 8, 30, 20, 31, 21), RoomLookPicture.nv21(f))
  }

  @Test fun separatePlanesWithSeveralRowsWork() {
    val f = YuvFrame(2, 4, bytes(1, 2, 3, 4, 5, 6, 7, 8), 2, bytes(20, 0, 21), bytes(30, 0, 31), 2, 1, 0L)
    assertArrayEquals(bytes(1, 2, 3, 4, 5, 6, 7, 8, 30, 20, 31, 21), RoomLookPicture.nv21(f))
  }
}
