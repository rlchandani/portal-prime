/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import com.immortal.launcher.StorageHealthPolicy.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words and limits of the "Storage" line on Device health. Pure JVM. */
class StorageHealthPolicyTest {
  private val mb = 1_000_000L

  @Test fun plentyOfSpaceOnlySaysHowMuch() {
    assertEquals("12 GB free", StorageHealthPolicy.label(12_000 * mb))
    assertEquals(Status.ROOMY, StorageHealthPolicy.status(12_000 * mb))
    assertNull(StorageHealthPolicy.advice(12_000 * mb))
  }

  @Test fun theLimitsAreExact() {
    assertEquals(Status.ROOMY, StorageHealthPolicy.status(1_900 * mb))
    assertEquals(Status.GETTING_FULL, StorageHealthPolicy.status(1_900 * mb - 1))
    assertEquals(Status.GETTING_FULL, StorageHealthPolicy.status(500 * mb))
    assertEquals(Status.ALMOST_FULL, StorageHealthPolicy.status(500 * mb - 1))
    assertEquals(Status.ALMOST_FULL, StorageHealthPolicy.status(1))
  }

  @Test fun aPortalRestingAtTheMediaCacheReserveIsNotGettingFull() {
    assertEquals(Status.ROOMY, StorageHealthPolicy.status(MediaCache.HEADROOM_BYTES))
    assertTrue(StorageHealthPolicy.GETTING_FULL_BELOW_BYTES < MediaCache.HEADROOM_BYTES)
  }

  @Test fun aFullDiskWithAKnownSizeIsAlmostFullWithAdvice() {
    val free = StorageHealthPolicy.measured(totalBytes = 16_000 * mb, freeBytes = 0L)
    assertEquals(Status.ALMOST_FULL, StorageHealthPolicy.status(free))
    assertEquals("Less than 1 MB, almost full", StorageHealthPolicy.label(free))
    assertEquals("Remove an app or some downloaded photos. New chores and reminders may not be saved.",
        StorageHealthPolicy.advice(free))
  }

  @Test fun unknownIsNotAvailableAndNeverAlmostFull() {
    assertNull(StorageHealthPolicy.measured(totalBytes = 0L, freeBytes = 0L))
    for (free in listOf(StorageHealthPolicy.measured(totalBytes = 0L, freeBytes = 0L), null, -1L)) {
      assertEquals(Status.UNKNOWN, StorageHealthPolicy.status(free))
      assertEquals("Not available", StorageHealthPolicy.label(free))
      assertNull(StorageHealthPolicy.advice(free))
    }
  }

  @Test fun sizesAreRoundedForReading() {
    assertEquals("1.9 GB, getting full", StorageHealthPolicy.label(1_890 * mb))
    assertEquals("1.9 GB free", StorageHealthPolicy.label(1_900 * mb))
    assertEquals("2 GB free", StorageHealthPolicy.label(1_960 * mb))
    assertEquals("9.9 GB free", StorageHealthPolicy.label(9_940 * mb))
    assertEquals("10 GB free", StorageHealthPolicy.label(9_960 * mb))
    assertEquals("13 GB free", StorageHealthPolicy.label(12_500 * mb))
    assertEquals("1 GB, getting full", StorageHealthPolicy.label(1_000 * mb))
    assertEquals("999 MB, getting full", StorageHealthPolicy.label(1_000 * mb - 1))
    assertEquals("499 MB, almost full", StorageHealthPolicy.label(500 * mb - 1))
    assertEquals("Less than 1 MB, almost full", StorageHealthPolicy.label(mb - 1))
  }

  @Test fun onlyAnAlmostFullPortalGetsAdvice() {
    assertNull(StorageHealthPolicy.advice(1_000 * mb))
    assertEquals("Remove an app or some downloaded photos. New chores and reminders may not be saved.",
        StorageHealthPolicy.advice(480 * mb))
  }
}
