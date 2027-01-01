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

  @Test fun aListenerThatLostTheConnectionIsWaitedForForAnHour() {
    wait.left(wait.joined("a"), goodbye = false)
    now += 60 * 60_000L - 1
    assertFalse("it is reconnecting", wait.over)
    val back = wait.joined("a")
    wait.left(back, goodbye = true)
    now += IntercomWait.LIMIT_MS
    assertTrue("back, and then stopped by its person", wait.over)
    wait.left(wait.joined("a"), goodbye = false)
    now += 60 * 60_000L
    assertTrue("an hour, no longer", wait.over)
  }

  @Test fun theOldConnectionOfAPortalThatIsAlreadyBackCountsForNothing() {
    val stuck = wait.joined("a")
    val fresh = wait.joined("a")
    wait.left(stuck, goodbye = false)
    wait.left(fresh, goodbye = true)
    now += IntercomWait.LIMIT_MS
    assertTrue(wait.over)
  }

  private fun asked() = IntercomWait(asked = true) { now }

  @Test fun anAskedRoomClosesAfterTheLastSignOfLife() {
    val room = asked()
    val visit = room.joined("a")
    for (s in 0..3_600 step 5) { now = s * 1_000L; room.sign("a") }
    now += IntercomWait.SILENT_MS - 1
    assertFalse(room.over)
    now++
    assertTrue("the connection still stands, but nobody is there", room.over)
    room.left(visit, goodbye = false)
    assertTrue("nor is it held for an hour", room.over)
  }

  @Test fun aListenerThatIsBackInTimeKeepsTheAskedRoomOpen() {
    val room = asked()
    val visit = room.joined("a"); room.sign("a")
    now = 5_000L; room.left(visit, goodbye = false)
    now = 74_000L; room.joined("a")
    now = 74_000L + IntercomWait.SILENT_MS - 1
    assertFalse("coming back is a sign too", room.over)
    now++
    assertTrue(room.over)
  }

  @Test fun eachListenerHasASignOfItsOwn() {
    val room = asked()
    room.joined("a"); room.joined("b"); room.sign("a"); room.sign("b")
    now = 40_000L; room.sign("b")
    now = IntercomWait.SILENT_MS
    assertEquals("a's connection is cut, b hears on", setOf("a"), room.dropSilent())
    assertEquals(setOf("b"), room.listeners)
    assertFalse(room.over)
    assertEquals("once", emptySet<String>(), room.dropSilent())
    now = 40_000L + IntercomWait.SILENT_MS
    assertTrue("the last one is gone", room.over)
  }

  @Test fun theRoomStaysOpenForTheOtherOneWhenOneSaysGoodbye() {
    val room = asked()
    val a = room.joined("a"); val b = room.joined("b"); room.sign("a"); room.sign("b")
    room.left(a, goodbye = true)
    assertEquals(setOf("b"), room.listeners)
    assertFalse(room.over)
    room.left(b, goodbye = true)
    assertTrue(room.over)
  }

  @Test fun aStuckConnectionThatEndsAfterTheGoodbyeHoldsNothingOpen() {
    val room = asked()
    val stuck = room.joined("a"); val fresh = room.joined("a")
    room.left(fresh, goodbye = true)
    room.left(stuck, goodbye = false)
    assertTrue(room.over)
  }

  @Test fun anAskedRoomClosesWhenItsListenerSaysGoodbyeOrNeverComes() {
    val left = asked()
    left.left(left.joined("a"), goodbye = true)
    assertTrue("no END needed", left.over)
    val never = asked()
    now += IntercomWait.FIRST_MS - 1
    assertFalse(never.over)
    now++
    assertTrue(never.over)
  }

  @Test fun anOlderListenerGivesNoSignAndItsLostConnectionCountsAsLong() {
    val room = asked()
    val visit = room.joined("a")
    now = 2 * 60 * 60_000L
    assertFalse("connected, it needs no sign", room.over)
    room.left(visit, goodbye = false)
    now += 23_000L
    assertFalse("its slowest first tries", room.over)
    room.left(room.joined("a"), goodbye = false)
    now += IntercomWait.SILENT_MS - 1
    assertFalse(room.over)
    now++
    assertTrue("not an hour", room.over)
  }

  @Test fun anOlderListenerThatDroppedDoesNotHoldTheMicrophoneForTheOther() {
    for (goodbye in listOf(false, true)) {
      now = 0L
      val room = asked()
      val signing = room.joined("a"); room.sign("a")
      room.left(room.joined("old"), goodbye = false)
      now = 10_000L; room.sign("a")
      if (goodbye) {
        room.left(signing, goodbye = true)
        assertTrue("a goodbye, and nobody is connected any more", room.over)
      } else {
        now += IntercomWait.SILENT_MS - 1
        assertFalse(room.over)
        now++
        assertTrue("both are gone for 75 s", room.over)
      }
    }
  }

  /** The monitor's own short gap is not ended by somebody else who stops. */
  @Test fun aGoodbyeDoesNotEndItForOneThatGivesSignsAndIsComingBack() {
    val room = asked()
    val a = room.joined("a"); val b = room.joined("b"); room.sign("a"); room.sign("b")
    room.left(a, goodbye = false)
    room.left(b, goodbye = true)
    assertEquals(setOf("a"), room.listeners)
    now = IntercomWait.SILENT_MS
    assertTrue(room.over)
  }

  @Test fun aBroadcastSomebodyStartedHereNeedsNoSigns() {
    val visit = wait.joined("a"); wait.sign("a")
    now = 9 * 60 * 60_000L
    assertFalse(wait.over)
    wait.left(visit, goodbye = true)
    assertFalse("its person is here and may wait for others", wait.over)
  }

  @Test fun signsAreCountedAndTheGoodbyeAfterThemIsStillHeard() {
    loopback().use { server ->
      val listener = Socket(server.inetAddress, server.localPort)
      server.accept().use { room ->
        val signs = java.util.concurrent.CountDownLatch(3)
        IntercomSockets.giveSigns(listener, everyMs = 20)
        Thread { signs.await(); IntercomSockets.sayGoodbye(listener, waitMs = 200) }.start()
        assertTrue(IntercomSockets.awaitGoodbye(room, signs::countDown))
        assertEquals(0L, signs.count)
      }
      listener.close()
    }
  }

  @Test fun aRoomThatAsksForSignsIsUnderstoodAndAnOlderPortalHearsNothing() {
    val key = ByteArray(32) { 7 }
    val wire = java.io.ByteArrayOutputStream()
    val sound = ByteArray(2_048) { 5 }
    IntercomSealingOutputStream(wire, key).run { askForSigns(); write(sound, 0, sound.size) }
    var asked = 0
    val heard = IntercomOpeningInputStream(wire.toByteArray().inputStream(), key) { asked++ }.readBytes()
    assertEquals(1, asked)
    assertTrue("only the room is played", sound.contentEquals(heard))
    val samples = IntercomFrames.ASKS_SIGNS.toList().chunked(2).map { (low, high) -> (high.toInt() shl 8) or (low.toInt() and 0xff) }
    assertTrue("what an older Portal plays of it can't be heard: $samples", samples.all { it in -4..4 })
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
