/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher.jarvis.wake

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stopping and starting "Hey Jarvis" while its models still load must never put two threads on the same model. */
class WakeCaptureThreadTest {
  private val loading = CountDownLatch(1)
  private val inside = AtomicInteger()
  private val most = AtomicInteger()
  private val runs = AtomicInteger()
  private val secondRan = CountDownLatch(1)
  private val capture = WakeCaptureThread("test-wake", joinMs = 20) { session ->
    val now = inside.incrementAndGet()
    most.accumulateAndGet(now, ::maxOf)
    if (runs.incrementAndGet() == 1) loading.await(WAIT_S, TimeUnit.SECONDS) else secondRan.countDown()
    while (session.live) Thread.sleep(1)
    inside.decrementAndGet()
  }

  @Test fun aNewSessionWaitsForAStoppedOneThatIsStillLoading() {
    capture.start()
    awaitRuns(1)
    capture.stop() // gives up after joinMs: the first is still loading
    assertFalse(capture.active)
    capture.start()
    assertTrue(capture.active)
    assertFalse("the second must not run beside the first", secondRan.await(100, TimeUnit.MILLISECONDS))
    loading.countDown()
    assertTrue("the first ends although a newer session is live", secondRan.await(WAIT_S, TimeUnit.SECONDS))
    assertEquals(1, most.get())
    capture.stop()
  }

  @Test fun theModelsAreFreedOnlyAfterTheLastThreadEnded() {
    val freed = CountDownLatch(1)
    val insideWhenFreed = AtomicInteger(-1)
    capture.start()
    awaitRuns(1)
    capture.close { insideWhenFreed.set(inside.get()); freed.countDown() }
    assertFalse(freed.await(100, TimeUnit.MILLISECONDS))
    loading.countDown()
    assertTrue(freed.await(WAIT_S, TimeUnit.SECONDS))
    assertEquals(0, insideWhenFreed.get())
  }

  @Test fun aSessionStoppedWhileItWaitsNeverRuns() {
    capture.start()
    awaitRuns(1)
    capture.stop(); capture.start(); capture.stop()
    val freed = CountDownLatch(1)
    capture.close { freed.countDown() }
    loading.countDown()
    assertTrue(freed.await(WAIT_S, TimeUnit.SECONDS))
    assertEquals(1, runs.get())
  }

  @Test fun closingWithoutASessionFreesAtOnce() {
    var freed = false
    capture.close { freed = true }
    assertTrue(freed)
  }

  private fun awaitRuns(n: Int) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
    while (runs.get() < n && System.nanoTime() < end) Thread.sleep(1)
    assertEquals(n, runs.get())
  }

  private companion object { const val WAIT_S = 5L }
}
