/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.util.Log
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito

class NetworkPhotoCopyTest {
  @get:Rule val temporary = TemporaryFolder()
  private val copy: File by lazy { File(temporary.root, "copy") }
  private val photo = ByteArray(300_000) { (it % 251).toByte() }

  @Test fun `three readings from the start take the bytes from the network once`() {
    val source = Source(photo)
    NetworkPhotoCopy.of(source, copy) { reopen ->
      // The first reader stops early, as one does that only wants the size.
      reopen()!!.use { assertArrayEquals(photo.copyOf(100), ByteArray(100).also { head -> assertEquals(100, it.read(head)) }) }
      assertEquals("Only what was asked for", 100, source.given)
      repeat(2) { assertArrayEquals(photo, reopen()!!.use(InputStream::readBytes)) }
    }
    assertEquals(photo.size, source.given)
    assertTrue(source.closed)
    assertFalse(copy.exists())
  }

  @Test fun `single bytes are passed on unsigned`() {
    val bytes = byteArrayOf(-1, 0, 127)
    NetworkPhotoCopy.of(Source(bytes), copy) { reopen ->
      reopen()!!.use { assertEquals(listOf(255, 0, 127, -1), List(4) { _ -> it.read() }) }
      assertArrayEquals(bytes, reopen()!!.use(InputStream::readBytes))
    }
  }

  @Test fun `a photo at the limit is read and one byte more is skipped`() {
    val limit = photo.size.toLong()
    NetworkPhotoCopy.of(Source(photo), copy, limit) { reopen -> reopen(); assertNotNull(reopen()?.also(InputStream::close)) }
    val longer = Source(photo + ByteArray(1_000_000))
    Mockito.mockStatic(Log::class.java).use {
      NetworkPhotoCopy.of(longer, copy, limit) { reopen ->
        reopen()
        assertNull(reopen())
        assertNull("Still too long the next time", reopen())
        assertTrue("No more than the limit is stored", copy.length() <= limit)
      }
    }
    assertTrue("The rest is not fetched", longer.given < photo.size + 100_000)
    assertFalse(copy.exists())
  }

  @Test fun `a broken connection closes the source and leaves no copy`() {
    val source = Source(photo, breaksAt = 200_000)
    assertThrows(IOException::class.java) { NetworkPhotoCopy.of(source, copy) { reopen -> reopen(); reopen(); Unit } }
    assertTrue(source.closed)
    assertFalse(copy.exists())
  }

  private class Source(bytes: ByteArray, private val breaksAt: Int = Int.MAX_VALUE) : InputStream() {
    private val all = ByteArrayInputStream(bytes)
    var given = 0
    var closed = false
    override fun read(): Int = throw AssertionError("One byte at a time is too slow over a network")
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      if (given >= breaksAt) throw IOException("generated break")
      return all.read(buffer, offset, length).also { if (it > 0) given += it }
    }
    override fun close() { closed = true }
  }
}
