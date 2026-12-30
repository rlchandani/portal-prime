/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The settings index depends only on the program, so one copy serves Home, Settings and Jarvis. */
class SettingsSearchIndexOnceTest {
  private val row = ApprovedSettingsSearchResult("Brightness", "display", "display.brightness")

  /** What [ask] answers to ten threads let go at the same moment. */
  private fun <T> tenAtOnce(ask: () -> T): List<T> {
    val threads = 10
    val pool = Executors.newFixedThreadPool(threads)
    val ready = CountDownLatch(threads)
    val go = CountDownLatch(1)
    try {
      val answers = List(threads) { pool.submit(Callable { ready.countDown(); go.await(); ask() }) }
      assertTrue(ready.await(10, TimeUnit.SECONDS))
      go.countDown()
      return answers.map { it.get(30, TimeUnit.SECONDS) }
    } finally {
      pool.shutdownNow()
    }
  }

  @Test fun everyCallerGetsTheSameIndex() {
    val first = approvedSettingsSearchIndex()
    assertSame(first, approvedSettingsSearchIndex())
    tenAtOnce { approvedSettingsSearchIndex() }.forEach { assertSame(first, it) }
  }

  @Test fun theKeptIndexEqualsAFreshOne() {
    val fresh = buildApprovedSettingsSearchIndex()
    assertNotSame(fresh, buildApprovedSettingsSearchIndex())
    assertTrue(fresh.isNotEmpty())
    assertEquals(fresh, approvedSettingsSearchIndex())
  }

  @Test fun tenCallersAtOnceBuildItOnce() {
    val builds = AtomicInteger()
    val index = settingsIndexBuiltOnce {
      builds.incrementAndGet()
      Thread.sleep(100) // long enough for the other nine to arrive while it is being built
      listOf(row)
    }
    assertEquals("nothing is built before somebody asks", 0, builds.get())
    val answers = tenAtOnce { index.value }
    assertEquals(1, builds.get())
    answers.forEach { assertSame(answers.first(), it) }
    assertEquals(listOf(row), answers.first())
  }

  @Test fun aBuildThatFailedIsTriedAgain() {
    var builds = 0
    val index = settingsIndexBuiltOnce { if (++builds == 1) error("synthetic") else listOf(row) }
    assertTrue(runCatching { index.value }.isFailure)
    assertEquals(listOf(row), index.value)
    assertEquals(2, builds)
  }

  @Test fun noCallerCanChangeWhatTheOthersSee() {
    val index = settingsIndexBuiltOnce { arrayListOf(row) }.value
    @Suppress("UNCHECKED_CAST")
    assertTrue(runCatching { (index as MutableList<ApprovedSettingsSearchResult>).clear() }.isFailure)
    assertEquals(listOf(row), index)
  }
}
