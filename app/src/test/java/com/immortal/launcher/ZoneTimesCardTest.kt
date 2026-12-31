/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.ZoneOffset
import java.time.zone.ZoneRules
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The world clock cards get their time zone rules after they are first drawn, and must be drawn again then. */
class ZoneTimesCardTest {
  private class Device(private val hours: Int) : DeviceZones {
    override val version: String? = null
    override val ids: Set<String> = emptySet()
    override fun rules(id: String): ZoneRules = ZoneOffset.ofHours(hours).rules
  }

  private val current = ZoneTimes(Device(3), null)
  private val plain = ZoneTimes(Device(2), null)

  /** Lets the real background threads finish; gives up after [WAIT_MS], and the assertion after it fails. */
  private suspend fun until(settle: suspend () -> Unit, done: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS)
    settle()
    while (!done() && System.nanoTime() < end) {
      delay(5)
      settle()
    }
  }

  @Test fun theCardIsDrawnAgainWhenTheFirstLoadFinishes() {
    var loaded: ZoneTimes? = null
    val drawn = mutableListOf<ZoneTimes?>()
    val zones = listOf("Test/First")
    HomeComposition().run({
      drawn.add(rememberZoneTimes(zones, { loaded }, { current.also { loaded = it } }, { plain }, NEVER_MS))
    }) { settle ->
      assertNull("nothing is loaded yet", drawn.single())
      until(settle) { drawn.last() != null }
      assertSame(current, drawn.last())
    }
    // Another card, later in the same process, has them at once.
    val later = mutableListOf<ZoneTimes?>()
    HomeComposition().run({
      later.add(rememberZoneTimes(zones, { loaded }, { current }, { plain }, NEVER_MS))
    }) { assertSame(current, later.single()) }
  }

  @Test fun aLoadThatFailsShowsTimesByTheDevicesOwnRules() {
    var shown: ZoneTimes? = null
    val zones = listOf("Test/Fails")
    HomeComposition().run({
      shown = rememberZoneTimes(zones, { null }, { throw IllegalStateException("no rules") }, { plain }, NEVER_MS)
    }) { settle ->
      until(settle) { shown != null }
      assertSame(plain, shown)
    }
  }

  @Test fun aSlowLoadShowsTheDevicesTimesUntilItIsDone() {
    val gate = CountDownLatch(1)
    val drawn = mutableListOf<ZoneTimes?>()
    val zones = listOf("Test/Slow")
    try {
      HomeComposition().run({
        drawn.add(rememberZoneTimes(zones, { null }, { gate.await(WAIT_MS, TimeUnit.MILLISECONDS); current }, { plain }, 20L))
      }) { settle ->
        until(settle) { drawn.last() != null }
        assertSame(plain, drawn.last())
        gate.countDown()
        until(settle) { drawn.last() === current }
        assertEquals(listOf(null, plain, current), drawn)
      }
    } finally {
      gate.countDown()
    }
  }

  private companion object {
    const val WAIT_MS = 5_000L
    const val NEVER_MS = 600_000L
  }
}
