/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OtaHttpTest {
  private val body = ByteArray(200_000) { (it % 251).toByte() }

  @Test fun copyHashesWhatItWrites() {
    val out = ByteArrayOutputStream()
    val result = OtaHttp.copyBounded(ByteArrayInputStream(body), out, body.size.toLong())
    assertEquals(body.size.toLong(), result.bytes)
    assertEquals(OtaIntegrity.sha256Hex(body), result.sha256)
    assertArrayEquals(body, out.toByteArray())
  }

  @Test fun oneByteOverTheManifestSizeFails() {
    assertThrows(OtaIntegrityException::class.java) {
      OtaHttp.copyBounded(ByteArrayInputStream(body), ByteArrayOutputStream(), body.size - 1L)
    }
  }

  private fun percents(bytes: Int, limit: Long): List<Int> = buildList {
    val nowhere = object : OutputStream() {
      override fun write(b: Int) = Unit
      override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
    OtaHttp.copyBounded(ByteArrayInputStream(ByteArray(bytes)), nowhere, limit) { add(it) }
  }

  @Test fun eachPercentIsToldOnceUpToTheWhole() {
    // Three reads for each percent.
    val size = 64 * 1024 * 300
    assertEquals((1..100).toList(), percents(size, size.toLong()))
  }

  @Test fun aSmallFileSkipsPercentsAndAShortOneStopsWhereItIs() {
    val told = percents(200_000, 200_000)
    assertEquals(100, told.last())
    assertEquals(told.distinct().sorted(), told)
    assertEquals(listOf(5), percents(10, 200))
    assertEquals("less than one percent", emptyList<Int>(), percents(10, 200_000))
    assertEquals(emptyList<Int>(), percents(0, 0))
  }

  @Test fun shortBodyIsReportedForTheSizeCheck() {
    val result = OtaHttp.copyBounded(ByteArrayInputStream(body, 0, 10), ByteArrayOutputStream(), body.size.toLong())
    assertEquals(10L, result.bytes)
  }
}
