/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A ring handed to a poll whose phone is gone reaches that phone's next poll; one that arrived never comes twice. */
class CallPhoneRingAgainTest {
  private val id = "0123456789abcdef"
  private val newer = "fedcba9876543210"
  private val t0 = 1_000_000L
  private val again = CallPhones.RING_AGAIN_MS

  private fun phone(n: Int) = "ph" + "%016x".format(0x216000 + n)
  private fun info(waitMs: Long = 0L) = CallPhoneWire.PollInfo("Phone", emptyMap(), waitMs > 0, waitMs)
  private fun post(who: String, type: String = CallWire.RING, call: String = id, at: Long = t0) =
      CallPhoneMailbox.post(who, type, JSONObject().put("i", call), at)
  private fun poll(who: String, at: Long) = CallPhoneMailbox.poll(who, info(), at).messages.map { it.type }

  // --- the ring comes again -----------------------------------------------------------------

  @Test fun withoutAWordFromThePhoneTheNextPollGetsTheRingAgain() {
    val who = phone(1)
    post(who)
    assertEquals(listOf(CallWire.RING), poll(who, t0 + 100))
    assertEquals("its reply may be on the way", emptyList<String>(), poll(who, t0 + 100 + again - 1))
    assertEquals(listOf(CallWire.RING), poll(who, t0 + 100 + again))
    assertEquals("and waits anew", emptyList<String>(), poll(who, t0 + 100 + again + 1_000))
  }

  @Test fun notAfterThePortalWouldHaveGivenUp() {
    val who = phone(2)
    post(who)
    assertEquals(listOf(CallWire.RING), poll(who, t0 + 100))
    assertEquals(emptyList<String>(), poll(who, t0 + CallTimings.DIAL_ACK_MS))
  }

  @Test fun onceThePhoneSaidAnythingAboutTheCallItNeverComesAgain() {
    val who = phone(3)
    post(who)
    poll(who, t0 + 100)
    CallPhoneMailbox.confirmRing(who, id) // what the route does with a reply, an end or an offer
    assertEquals(emptyList<String>(), poll(who, t0 + 100 + again))
  }

  @Test fun aWordAboutAnotherCallLeavesItThere() {
    val who = phone(4)
    post(who)
    poll(who, t0 + 100)
    CallPhoneMailbox.confirmRing(who, newer)
    assertEquals(listOf(CallWire.RING), poll(who, t0 + 100 + again))
  }

  /** Asked into the same group call twice: both rings have the call's id. */
  @Test fun aLateWordAboutTheFirstRingLeavesTheSecondOneThere() {
    val who = phone(12)
    val gaveUp = t0 + CallTimings.DIAL_ACK_MS
    post(who)
    assertEquals(listOf(CallWire.RING), poll(who, t0 + 3_800))
    CallPhoneMailbox.dropRing(who, id) // the Portal gives up
    post(who, CallWire.END, at = gaveUp)
    post(who, at = gaveUp + 100) // and is asked to ring it again
    CallPhoneMailbox.confirmRing(who, id) // now "ringing" for the first ring comes in
    assertEquals(listOf(CallWire.END, CallWire.RING), poll(who, gaveUp + 200))
    CallPhoneMailbox.confirmRing(who, id) // and for the second one
    assertEquals(emptyList<String>(), poll(who, gaveUp + 200 + again))
  }

  @Test fun givingUpTakesBothTheRingThatWasTakenAndTheOneThatWasNot() {
    val taken = PhoneMessage(CallWire.RING, JSONObject().put("i", id).toString(), t0, handedMs = t0 + 100)
    val waiting = taken.copy(handedMs = null)
    assertEquals(emptyList<PhoneMessage>(), CallPhones.withoutRing(listOf(taken, waiting), id))
    assertEquals(listOf(waiting), CallPhones.confirmed(listOf(taken, waiting), id))
    assertEquals("another call's", listOf(taken, waiting), CallPhones.confirmed(listOf(taken, waiting), newer))
  }

  @Test fun onlyRingsComeAgainAndNewMessagesDontWaitForThem() {
    val who = phone(5)
    post(who)
    post(who, CallWire.MEDIA)
    assertEquals(listOf(CallWire.RING, CallWire.MEDIA), poll(who, t0 + 100))
    post(who, CallWire.JOIN, at = t0 + 200)
    assertEquals(listOf(CallWire.JOIN), poll(who, t0 + 300))
    assertEquals(listOf(CallWire.RING), poll(who, t0 + 100 + again))
  }

  @Test fun theNextWaitEndsWhenTheRingIsDueAgain() {
    val ring = PhoneMessage(CallWire.RING, JSONObject().put("i", id).toString(), t0)
    assertEquals(0L, CallPhones.waitMs(listOf(ring), t0))
    val taken = CallPhones.take(listOf(ring), t0 + 100)
    assertEquals("the phone sees nothing of the bookkeeping", listOf(ring), taken.messages)
    assertEquals(listOf(ring.copy(handedMs = t0 + 100)), taken.left)
    assertEquals(again - 400, CallPhones.waitMs(taken.left, t0 + 500))
    assertEquals(0L, CallPhones.waitMs(taken.left, t0 + 100 + again))
    assertNull("given up", CallPhones.waitMs(taken.left, t0 + CallTimings.DIAL_ACK_MS))
    assertNull(CallPhones.waitMs(emptyList(), t0))
  }

  // --- parked polls: a real thread, a clock that only the test moves --------------------------

  private class Parked(val who: String, val clock: AtomicLong, info: CallPhoneWire.PollInfo) {
    @Volatile var polled: CallPhoneMailbox.Polled? = null
    private val at = clock.get()
    private val thread = Thread { polled = CallPhoneMailbox.poll(who, info, at, clock::get) }.apply { isDaemon = true; start() }

    /** Until the poll waits here. */
    fun settle() = apply {
      val limit = System.nanoTime() + 5_000_000_000L
      while (thread.state != Thread.State.TIMED_WAITING && System.nanoTime() < limit) Thread.sleep(5)
      assertEquals(Thread.State.TIMED_WAITING, thread.state)
    }

    fun end(): CallPhoneMailbox.Polled {
      thread.join(5_000)
      assertFalse("still parked", thread.isAlive)
      return polled!!
    }
  }

  private fun park(who: String, clock: AtomicLong) = Parked(who, clock, info(CallPhones.MAX_WAIT_MS)).settle()

  @Test fun aNewerPollEndsTheParkedOneEmptyAndGetsTheRing() {
    val who = phone(6)
    val clock = AtomicLong(t0)
    val dead = park(who, clock) // of the app that was killed
    clock.set(t0 + 4_000)
    assertEquals(emptyList<String>(), poll(who, t0 + 4_000)) // the app is open again
    val ended = dead.end()
    assertEquals(emptyList<PhoneMessage>(), ended.messages)
    assertEquals("the wait it was granted, or the app would think there is no room", CallPhones.MAX_WAIT_MS, ended.grantedMs)
    post(who, at = t0 + 5_000)
    assertEquals(listOf(CallWire.RING), poll(who, t0 + 6_000))
  }

  @Test fun aNewerParkedPollTakesItsPlace() {
    val who = phone(7)
    val clock = AtomicLong(t0)
    val dead = park(who, clock)
    clock.set(t0 + 4_000)
    val live = park(who, clock)
    assertEquals(emptyList<PhoneMessage>(), dead.end().messages)
    assertTrue("the old one's end doesn't unpark the phone",
        CallPhoneMailbox.phone(who)!!.reachable(t0 + 4_000 + CallPhones.REACHABLE_MS + 1_000))
    clock.set(t0 + 5_000)
    post(who, at = t0 + 5_000)
    assertEquals(listOf(CallWire.RING), live.end().messages.map { it.type })
  }

  @Test fun replacedPollsLeaveTheParkingSpacesToOthers() {
    val clock = AtomicLong(t0)
    val first = phone(8)
    val polls = List(4) { park(first, clock) }
    polls.dropLast(1).forEach { it.end() }
    val second = park(phone(9), clock) // of two spaces
    post(first)
    post(second.who)
    assertEquals(1, polls.last().end().messages.size)
    assertEquals(1, second.end().messages.size)
  }

  @Test fun anotherPhonesPollStaysParked() {
    val clock = AtomicLong(t0)
    val parked = park(phone(10), clock)
    poll(phone(11), t0)
    post(parked.who)
    assertEquals(listOf(CallWire.RING), parked.end().messages.map { it.type })
  }

  // --- the route needs an Android device, so its text -----------------------------------------

  @Test fun everythingThePhoneSaysAboutACallConfirmsItsRingBeforeItIsActedOn() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }
    val route = File(root, "CallingPhoneRoute.kt").readText()
    fun body(name: String) = route.substringAfter("private fun $name(").substringBefore("\n  }\n")
    val send = body("send")
    assertTrue(send.indexOf("confirmRing(phoneId, b.optString(\"i\"))") in 0 until send.indexOf("return when (type)"))
    val offer = body("offer")
    assertTrue(offer.indexOf("confirmRing(auth.phoneId, offer.callId)") in 0 until offer.indexOf("acceptRemoteOffer"))
  }
}
