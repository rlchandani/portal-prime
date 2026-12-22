/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sunrise and sunset tones after a failed sun-time lookup. */
class GoldenHourRetryTest {
  private val device = AlarmTestDevice().apply { put("immortal_chime", "golden_hour_on" to true) }
  private val now = 1_000_000_000L
  private val sun = listOf(Weather.SunTimes(now + 1_000L, now + 2_000L, 0))

  private fun AlarmTestDevice.lookup(days: List<Weather.SunTimes>?) =
      ChimeScheduler.armGoldenHour(context, checkNotNull(ChimeScheduler.goldenWork.begin { true }), days, now)

  private fun AlarmTestDevice.actions() = armed.values.map { it.action }.toSet()

  @Test fun aFailedLookupIsTriedAgain() = device.use {
    lookup(null)
    val retry = armed.getValue(ChimeScheduler.RC_GOLDEN_RETRY)
    assertEquals(ChimeScheduler.ACTION_GOLDEN_RETRY, retry.action)
    assertEquals(now + ChimeScheduler.GOLDEN_RETRY_MS, retry.atMs)
  }

  @Test fun aFailedLookupKeepsTheTimesAlreadyArmed() = device.use {
    lookup(sun)
    lookup(null)
    assertEquals(setOf(ChimeScheduler.ACTION_GOLDEN_SUNRISE, ChimeScheduler.ACTION_GOLDEN_SUNSET,
        ChimeScheduler.ACTION_GOLDEN_RETRY), actions())
  }

  @Test fun successEndsTheRetries() = device.use {
    lookup(null)
    lookup(sun)
    assertNull(armed[ChimeScheduler.RC_GOLDEN_RETRY])
    assertEquals(setOf(ChimeScheduler.ACTION_GOLDEN_SUNRISE, ChimeScheduler.ACTION_GOLDEN_SUNSET), actions())
  }

  @Test fun nothingIsArmedOnceTheTonesAreOff() = device.use {
    put("immortal_chime", "golden_hour_on" to false)
    lookup(null)
    assertEquals(emptySet<String>(), actions())
  }
}
