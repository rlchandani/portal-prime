/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class HomeAppsStartupLogTest {
  private var now = 5_000L
  private val lines = mutableListOf<String>()
  private val startup = HomeAppsStartupLog({ now - 4_000L }, { now }, { lines += it })

  @Test fun theFirstPublishedListWritesOneLineWithBothTimes() {
    val apps = startup.timeLoad { now += 600; listOf("a", "b") }
    assertEquals(listOf("a", "b"), apps)
    assertEquals("nothing is available before the list is published", emptyList<String>(), lines)
    now += 5
    startup.published(2)
    assertEquals(listOf("apps-ready sinceProcessStartMs=1605 loadAppsMs=600 apps=2"), lines)
  }

  @Test fun laterLoadsInTheSameProcessWriteNothing() {
    repeat(3) { startup.timeLoad { listOf("a") }; startup.published(1) }
    assertEquals(1, lines.size)
  }

  @Test fun aFailedLoadStillFailsAsBeforeAndTheNextOneIsLogged() {
    try { startup.timeLoad<String> { error("no package manager") }; fail("expected the load to fail") }
    catch (expected: IllegalStateException) { assertEquals("no package manager", expected.message) }
    startup.timeLoad { now += 40; listOf("a") }
    startup.published(1)
    assertEquals(listOf("apps-ready sinceProcessStartMs=1040 loadAppsMs=40 apps=1"), lines)
  }

  @Test fun aBrokenLogNeverReachesTheLoad() {
    HomeAppsStartupLog({ error("clock") }, { now }, { error("log") }).published(1)
  }

  @Test fun theInventoryReportsOnlyAListItReallyPublished() {
    val published = mutableListOf<List<String>>()
    val cache = HomePresentationInventoryCache<String> { published.add(it) }
    var scans = 0
    val list = cache.load {
      scans++
      assertNull(cache.peek())
      if (scans == 1) { cache.invalidate(); listOf("old") } else listOf("new")
    }
    cache.load { error("already loaded") }
    assertEquals(1, published.size)
    assertSame(list, published.single())
    assertEquals(listOf("new"), list)
  }
}
