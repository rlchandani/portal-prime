/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** A phone that opens after the Portal gave up ringing it must not ring for the dead call. */
class CallPhoneRingDropTest {
  private val kitchen = CallContact("22222222-2222-2222-2222-222222222222", "Kitchen")
  private val den = CallContact("33333333-3333-3333-3333-333333333333", "Den")
  private val phone = CallContact("ph0123456789abcdef", "Phone", kind = CallContact.Kind.PHONE)
  private val id = "0123456789abcdef"
  private val newer = "fedcba9876543210"
  private val t0 = 1_000_000L
  private val gone = listOf(CallEffect.DropRing(id, phone.deviceId))

  private fun reduce(s: CallState, e: CallEvent) = CallMachine.reduce(s, e)
  private fun drops(step: CallStep) = step.effects.filterIsInstance<CallEffect.DropRing>()

  private fun dialled(to: CallContact = phone) = reduce(CallState(), CallEvent.Dial(id, to, CallKind.CALL, true, t0)).state
  private fun ringing() = reduce(dialled(), CallEvent.Replied(id, phone.deviceId, CallReply.RINGING, null, t0 + 500)).state

  /** The Kitchen is live and [who] is being rung into the call from t0 + 10 s. */
  private fun adding(who: CallContact = phone, move: Boolean = false): CallState {
    var s = dialled(kitchen)
    s = reduce(s, CallEvent.RemoteAccepted(id, kitchen.deviceId, t0 + 1_000)).state
    s = reduce(s, CallEvent.MediaUp(id, t0 + 2_000, kitchen.deviceId)).state
    s = reduce(s, if (move) CallEvent.MoveTo(who, t0 + 10_000) else CallEvent.AddPerson(who, t0 + 10_000)).state
    assertNotNull(s.call!!.leg(who.deviceId))
    return s
  }

  // --- one to one ----------------------------------------------------------------------------

  @Test fun aPhoneThatNeverCollectedTheRing() {
    assertEquals(emptyList<CallEffect>(), drops(reduce(dialled(), CallEvent.Tick(t0 + CallTimings.DIAL_ACK_MS - 1))))
    val step = reduce(dialled(), CallEvent.Tick(t0 + CallTimings.DIAL_ACK_MS))
    assertEquals(CallEndReason.OFFLINE, step.state.ended!!.reason)
    assertEquals(gone, drops(step))
  }

  @Test fun noAnswer() = assertEquals(gone, drops(reduce(ringing(), CallEvent.Tick(t0 + 500 + CallTimings.RING_MS))))

  @Test fun cancelledOrLeftByThePerson() {
    assertEquals(gone, drops(reduce(dialled(), CallEvent.HangUp(t0 + 300))))
    assertEquals(gone, drops(reduce(dialled(), CallEvent.Left(t0 + 300))))
  }

  @Test fun failedBeforeTheAnswer() =
      assertEquals(gone, drops(reduce(dialled(), CallEvent.MediaFailed(id, CallEndReason.FAILED, t0 + 300))))

  @Test fun anAnsweredCallHasNoRingLeft() {
    val answered = reduce(ringing(), CallEvent.RemoteAccepted(id, phone.deviceId, t0 + 2_000))
    assertEquals(emptyList<CallEffect>(), drops(answered))
    assertEquals(emptyList<CallEffect>(), drops(reduce(answered.state, CallEvent.HangUp(t0 + 9_000))))
  }

  @Test fun aPortalOrACallFromThePhoneHasNoRingHere() {
    assertEquals(emptyList<CallEffect>(), drops(reduce(dialled(kitchen), CallEvent.HangUp(t0 + 300))))
    val incoming = reduce(CallState(), CallEvent.Incoming(id, phone, CallKind.CALL, true, null, 0, IncomingDecision.Ring(false), t0)).state
    assertEquals(emptyList<CallEffect>(), drops(reduce(incoming, CallEvent.Decline(t0 + 300))))
  }

  // --- group ---------------------------------------------------------------------------------

  @Test fun theGroupGoesOnWithoutThePhone() {
    for (move in listOf(false, true)) {
      val step = reduce(adding(move = move), CallEvent.Tick(t0 + 10_000 + CallTimings.DIAL_ACK_MS))
      assertNull(step.state.call!!.leg(phone.deviceId))
      assertEquals("move: $move", gone, drops(step))
    }
  }

  @Test fun thePhoneRangIntoTheGroupAndNobodyAnswered() {
    val s = reduce(adding(), CallEvent.Replied(id, phone.deviceId, CallReply.RINGING, null, t0 + 10_500)).state
    assertEquals(gone, drops(reduce(s, CallEvent.Tick(t0 + 10_000 + CallTimings.RING_MS))))
  }

  @Test fun theWholeGroupEndsWhileThePhoneIsRung() {
    assertEquals(gone, drops(reduce(adding(), CallEvent.HangUp(t0 + 11_000))))
    assertEquals("the only other member left", gone,
        drops(reduce(adding(), CallEvent.RemoteEnded(id, kitchen.deviceId, CallEndReason.HUNG_UP, t0 + 11_000))))
  }

  @Test fun theFirstMemberLeavesAndThePhoneRingsOn() {
    var s = adding(den)
    s = reduce(s, CallEvent.RemoteAccepted(id, den.deviceId, t0 + 11_000)).state
    s = reduce(s, CallEvent.MediaUp(id, t0 + 12_000, den.deviceId)).state
    s = reduce(s, CallEvent.AddPerson(phone, t0 + 13_000)).state
    val step = reduce(s, CallEvent.RemoteEnded(id, kitchen.deviceId, CallEndReason.HUNG_UP, t0 + 14_000))
    assertNotNull("still being rung", step.state.call!!.leg(phone.deviceId))
    assertEquals(emptyList<CallEffect>(), drops(step))
  }

  // --- the mailbox --------------------------------------------------------------------------

  private fun message(type: String, call: String, at: Long = t0) = PhoneMessage(type, JSONObject().put("i", call).toString(), at)

  @Test fun onlyTheRingOfThatCallGoes() {
    val queue = listOf(message(CallWire.RING, id), message(CallWire.END, id), message(CallWire.RING, newer))
    assertEquals(queue.drop(1), CallPhones.withoutRing(queue, id))
    assertEquals("nothing of it there", queue, CallPhones.withoutRing(queue, "0000000000000000"))
  }

  @Test fun aPhoneThatOpensLaterCollectsOnlyTheNewerCall() {
    val who = "ph00000000000215aa"
    val open = CallPhoneWire.PollInfo("Phone", emptyMap(), false, 0L)
    fun ring(call: String, at: Long) = CallPhoneMailbox.post(who, CallWire.RING, JSONObject().put("i", call), at)
    CallPhoneMailbox.dropRing(who, id) // nothing there yet
    ring(id, t0)
    CallPhoneMailbox.dropRing(who, id)
    assertEquals(emptyList<PhoneMessage>(), CallPhoneMailbox.poll(who, open, t0 + 5_000).messages)
    ring(id, t0 + 6_000)
    ring(newer, t0 + 7_000)
    CallPhoneMailbox.dropRing(who, id)
    assertEquals(listOf(message(CallWire.RING, newer, t0 + 7_000)), CallPhoneMailbox.poll(who, open, t0 + 8_000).messages)
  }
}
