/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A forgotten broadcast ends by itself, and a listener notices that the other Portal is gone. */
class IntercomWaitTest {
  private var now = 0L
  private val wait = IntercomWait { now }

  @Test fun aBroadcastNobodyListensToEndsAfterHalfAnHour() {
    now = IntercomWait.LIMIT_MS - 1
    assertFalse(wait.over)
    now++
    assertTrue(wait.over)
    assertEquals(30 * 60_000L, IntercomWait.LIMIT_MS)
  }

  @Test fun aListenerKeepsItAllNightAndTheWaitStartsWhenTheLastOneLeaves() {
    wait.joined(); wait.joined()
    now = 9 * 60 * 60_000L
    assertFalse(wait.over)
    wait.left()
    now += IntercomWait.LIMIT_MS
    assertFalse("one is still there", wait.over)
    wait.left()
    assertFalse(wait.over)
    now += IntercomWait.LIMIT_MS
    assertTrue(wait.over)
    wait.left() // one goodbye too many changes nothing
    wait.joined()
    assertFalse(wait.over)
  }

  private fun loopback() = ServerSocket(0, 1, InetAddress.getLoopbackAddress())

  @Test fun acceptGivesUpWhenTheWaitIsOverAndStillTakesAConnectionBefore() {
    loopback().use { server ->
      Socket(server.inetAddress, server.localPort).use { assertNotNull(IntercomSockets.accept(server, wait, tickMs = 20)?.also { s -> s.close() }) }
      assertNull(IntercomSockets.accept(server, IntercomWait { now.also { now += IntercomWait.LIMIT_MS / 4 } }, tickMs = 5))
    }
  }

  @Test fun stoppingTheBroadcastStillInterruptsTheAccept() {
    val server = loopback()
    Thread { Thread.sleep(50); server.close() }.start()
    assertThrows(SocketException::class.java) { IntercomSockets.accept(server, wait, tickMs = 5_000) }
  }

  @Test fun readingFromAVanishedPortalFails() {
    loopback().use { server ->
      Socket(server.inetAddress, server.localPort).use { listener ->
        server.accept().use { // connected, and never sends
          IntercomSockets.expectAudio(listener, silentMs = 20)
          assertThrows(SocketTimeoutException::class.java) {
            IntercomOpeningInputStream(listener.getInputStream(), ByteArray(32)).read(ByteArray(8), 0, 8)
          }
        }
      }
    }
  }
}
