/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A NAS that stops answering holds up its own read, and nothing else for long. */
class PhotoReadLaneTest {
  private val now = AtomicLong()
  private val lane = PhotoReadLane(now::get, limitMs = 8_000, maxLeftBehind = 2)

  /** A read that ignores interruption, like a socket that never answers. */
  private inner class Hung {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val done = CountDownLatch(1)
    val taken = lane.submit {
      started.countDown()
      while (release.count > 0) runCatching { release.await() }
      done.countDown()
    }
    fun begin() = apply { assertTrue(started.await(5, TimeUnit.SECONDS)) }
    fun end() { release.countDown(); assertTrue(done.await(5, TimeUnit.SECONDS)) }
  }

  private fun answers(): Boolean {
    val ran = CountDownLatch(1)
    return lane.submit { ran.countDown() } && ran.await(5, TimeUnit.SECONDS)
  }

  @Test fun aHungReadIsLeftBehindForTheNextPhoto() {
    val hung = Hung().begin()
    now.addAndGet(8_001)
    assertTrue(answers())
    hung.end()
    lane.close()
  }

  @Test fun aSlowReadWithinTheLimitIsWaitedFor() {
    val slow = Hung().begin()
    now.addAndGet(7_000)
    val order = CountDownLatch(1)
    assertTrue(lane.submit { order.countDown() })
    assertFalse(order.await(100, TimeUnit.MILLISECONDS))
    slow.end()
    assertTrue(order.await(5, TimeUnit.SECONDS))
    lane.close()
  }

  @Test fun onlySoManyThreadsAreEverStuck() {
    val hung = List(2) { Hung().begin().also { now.addAndGet(8_001) } }
    assertFalse("a dead NAS costs two threads, not one per photo", answers())
    hung[0].end()
    var again = false
    repeat(50) { if (!again) { again = answers(); if (!again) Thread.sleep(20) } }
    assertTrue("and reading goes on once one returns", again)
    hung[1].end()
    lane.close()
  }

  @Test fun afterClosingNothingIsRead() {
    lane.close()
    assertFalse(answers())
    assertEquals(0L, now.get())
  }
}
