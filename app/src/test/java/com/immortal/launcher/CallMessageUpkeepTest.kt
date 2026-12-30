/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The messages' regular clean-up runs on a worker, one round at a time, and survives a failure. */
class CallMessageUpkeepTest {
  @Test fun runsAwayFromItsCallerAndAFailureStopsNothing() {
    val scope = CoroutineScope(Dispatchers.IO)
    val caller = Thread.currentThread()
    val threads = CopyOnWriteArrayList<Thread>()
    val failures = AtomicInteger()
    val running = AtomicInteger()
    val most = AtomicInteger()
    val rounds = CountDownLatch(3)
    try {
      CallMessageUpkeep.start(scope, 5L, { failures.incrementAndGet() }, {
        threads.add(Thread.currentThread())
        error("disk")
      }, {
        most.accumulateAndGet(running.incrementAndGet()) { a, b -> maxOf(a, b) }
        Thread.sleep(20)
        running.decrementAndGet()
        rounds.countDown()
      })
      assertTrue("The second one runs, again and again", rounds.await(10, TimeUnit.SECONDS))
    } finally {
      scope.cancel()
    }
    assertFalse(caller in threads)
    assertTrue(failures.get() >= 3)
    assertEquals("Never two rounds at once", 1, most.get())
  }
}
