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
    val a = wait.joined("a"); val b = wait.joined("b")
    now = 9 * 60 * 60_000L
    assertFalse(wait.over)
    wait.left(a, goodbye = true)
    now += IntercomWait.LIMIT_MS
    assertFalse("one is still there", wait.over)
    wait.left(b, goodbye = true)
    assertFalse(wait.over)
    now += IntercomWait.LIMIT_MS
    assertTrue(wait.over)
    wait.left(b, goodbye = false) // it already left
    assertTrue(wait.over)
    wait.joined("a")
    assertFalse(wait.over)
  }

  @Test fun aListenerThatLostTheConnectionIsWaitedForAllNightButNotForEver() {
    wait.left(wait.joined("a"), goodbye = false)
    now += 9 * 60 * 60_000L
    assertFalse("it is reconnecting", wait.over)
    val back = wait.joined("a")
    wait.left(back, goodbye = true)
    now += IntercomWait.LIMIT_MS
    assertTrue("back, and then stopped by its person", wait.over)
    wait.left(wait.joined("a"), goodbye = false)
    now += IntercomWait.LOST_HOLD_MS
    assertTrue(wait.over)
  }

  @Test fun theOldConnectionOfAPortalThatIsAlreadyBackCountsForNothing() {
    val stuck = wait.joined("a")
    val fresh = wait.joined("a")
    wait.left(stuck, goodbye = false)
    wait.left(fresh, goodbye = true)
    now += IntercomWait.LIMIT_MS
    assertTrue(wait.over)
  }

  /** A listener with unread audio waiting, as it always has. */
  private fun leave(how: (Socket) -> Unit): Boolean = loopback().use { server ->
    val listener = Socket(server.inetAddress, server.localPort)
    server.accept().use { room ->
      repeat(20) { room.getOutputStream().write(ByteArray(1_000)) }
      how(listener)
      IntercomSockets.awaitGoodbye(room).also { listener.close() }
    }
  }

  @Test fun stoppingIsToldApartFromALostConnection() {
    assertTrue(leave { IntercomSockets.sayGoodbye(it, waitMs = 300) })
    assertFalse(leave { it.close() })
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
