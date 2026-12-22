/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MqttOutboxTest {
  private val failures = CopyOnWriteArrayList<Throwable>()
  private val outbox = MqttOutbox { failures += it }
  private val log = CopyOnWriteArrayList<String>()

  @Test fun writesRunInOrderOnOneOtherThread() {
    val threads = CopyOnWriteArrayList<Thread>()
    repeat(20) { i -> outbox.send { log += "$i"; threads += Thread.currentThread() } }
    outbox.finish(5_000) { log += "last" }
    assertEquals((0 until 20).map { "$it" } + "last", log.toList())
    assertEquals(1, threads.toSet().size)
    assertNotEquals(Thread.currentThread(), threads.first())
  }

  @Test fun aFailedWriteIsReportedAndTheNextOneStillRuns() {
    outbox.send { error("socket gone") }
    outbox.send { log += "next" }
    outbox.finish(5_000) {}
    assertEquals(listOf("socket gone"), failures.map { it.message })
    assertEquals(listOf("next"), log.toList())
  }

  @Test fun finishDropsDelayedAndLaterWritesSoTeardownIsLast() {
    outbox.send(delayMs = 60_000) { log += "late" }
    outbox.finish(5_000) { log += "teardown" }
    outbox.send { log += "after" }
    outbox.finish(50) { log += "twice" }
    assertEquals(listOf("teardown"), log.toList())
  }
}
