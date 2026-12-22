/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Links that stop answering, against a loopback server that accepts and then does nothing. */
class MqttClientLinkTest {
  private fun silent(block: (MqttClient) -> Unit) =
      ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
        val client = MqttClient("127.0.0.1", server.localPort, "t", "", "", will = null, log = {})
        try { block(client) } finally { client.close() }
      }

  private fun background(block: () -> Unit): Thread = Thread { runCatching(block) }.apply { isDaemon = true; start() }

  private fun assertEnds(thread: Thread) {
    thread.join(5_000)
    assertFalse("still blocked", thread.isAlive)
  }

  @Test fun aBrokerThatNeverAnswersTheHandshakeTimesOut() = silent { client ->
    assertEnds(background { client.connect(45, connectTimeoutMs = 200) })
  }

  @Test fun closeEndsAConnectionAttemptAtOnce() = silent { client ->
    val attempt = background { client.connect(45, connectTimeoutMs = 60_000) }
    Thread.sleep(200)
    assertTrue(attempt.isAlive)
    client.close()
    assertEnds(attempt)
  }

  @Test fun aClosedClientNeverConnects() = silent { client ->
    client.close()
    assertTrue(runCatching { client.connect(45) }.isFailure)
  }

  @Test fun closeEndsAWriteTheOtherSideNeverReads() = silent { client ->
    runCatching { client.connect(45, connectTimeoutMs = 200) } // TCP is up; the handshake isn't
    val writer = background { while (true) client.publish("t", ByteArray(1_000_000), retain = false) }
    Thread.sleep(500)
    assertTrue("the write should be stuck", writer.isAlive)
    val closed = CountDownLatch(1)
    background { client.close(); closed.countDown() }
    assertTrue(closed.await(5, TimeUnit.SECONDS))
    assertEnds(writer)
  }

  @Test fun onlyTheAnswerToThatPingCounts() = silent { client ->
    assertEquals(1L, client.ping())
    assertEquals(2L, client.ping())
    client.pongReceived()
    assertFalse(client.awaitPong(2, 50))
    background { Thread.sleep(50); client.pongReceived() }
    assertTrue(client.awaitPong(2, 5_000))
    background { Thread.sleep(50); client.close() }
    assertFalse("a closed link stops the wait", client.awaitPong(3, 60_000))
  }
}
