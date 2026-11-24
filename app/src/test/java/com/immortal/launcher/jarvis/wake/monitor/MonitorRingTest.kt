/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.monitor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** The circular pre-AGC snippet buffer: ordering, wrap-around, partial fills and reset. */
class MonitorRingTest {
  private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

  @Test fun capacityIsForcedEvenSoSamplesStayWhole() {
    assertEquals(8, MonitorRing(9).capacity)
    assertEquals(8, MonitorRing(8).capacity)
  }

  @Test fun snapshotBeforeFullReturnsOnlyWhatWasWritten() {
    val ring = MonitorRing(8)
    ring.append(bytes(1, 2, 3, 4), 4)
    assertArrayEquals(bytes(1, 2, 3, 4), ring.snapshot())
  }

  @Test fun exactlyFullReturnsEverythingInOrder() {
    val ring = MonitorRing(8)
    ring.append(bytes(1, 2, 3, 4, 5, 6, 7, 8), 8)
    assertArrayEquals(bytes(1, 2, 3, 4, 5, 6, 7, 8), ring.snapshot())
  }

  @Test fun overflowKeepsTheNewestCapacityBytesOldestFirst() {
    val ring = MonitorRing(8)
    ring.append(bytes(1, 2, 3, 4, 5, 6), 6)
    ring.append(bytes(7, 8, 9, 10), 4) // total 10 into an 8-byte ring: 1,2 fall off
    assertArrayEquals(bytes(3, 4, 5, 6, 7, 8, 9, 10), ring.snapshot())
  }

  @Test fun wrapAcrossManyAppendsStaysOrdered() {
    val ring = MonitorRing(6)
    repeat(10) { ring.append(bytes(2 * it, 2 * it + 1), 2) } // 0..19, newest 6 are 14..19
    assertArrayEquals(bytes(14, 15, 16, 17, 18, 19), ring.snapshot())
  }

  @Test fun appendClampsToEvenAndToSourceLength() {
    val ring = MonitorRing(8)
    ring.append(bytes(1, 2, 3), 3)       // odd length: only the first whole sample (1,2) is kept
    assertArrayEquals(bytes(1, 2), ring.snapshot())
    ring.append(bytes(9, 9), 99)         // length past the array is clamped
    assertArrayEquals(bytes(1, 2, 9, 9), ring.snapshot())
  }

  @Test fun snapshotDoesNotMutateTheRing() {
    val ring = MonitorRing(8)
    ring.append(bytes(1, 2, 3, 4), 4)
    val first = ring.snapshot()
    first[0] = 99
    assertArrayEquals(bytes(1, 2, 3, 4), ring.snapshot())
  }

  @Test fun resetEmptiesTheBuffer() {
    val ring = MonitorRing(8)
    ring.append(bytes(1, 2, 3, 4), 4)
    ring.reset()
    assertEquals(0, ring.snapshot().size)
    ring.append(bytes(5, 6), 2)
    assertArrayEquals(bytes(5, 6), ring.snapshot())
  }

  @Test fun zeroCapacityIsSafe() {
    val ring = MonitorRing(0)
    ring.append(bytes(1, 2), 2)
    assertEquals(0, ring.snapshot().size)
  }
}
