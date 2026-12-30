/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** A room call or drop-in never lands on another app's call; its caller hears the usual "busy". */
class CallBusyElsewhereTest {
  private val ring = "0123456789abcdef"
  private val kitchen = CallContact("22222222-2222-2222-2222-222222222222", "Kitchen")
  private val audio = Mockito.mock(AudioManager::class.java)
  private val context = Mockito.mock(Context::class.java).also { `when`(it.getSystemService(AudioManager::class.java)).thenReturn(audio) }

  private fun busy(ours: String? = null) = CallPolicy.busy(ours, ring) { RoutineScheduler.inCall(context) }

  private fun decide(kind: CallKind) = CallPolicy.decide(IncomingContext(kind = kind, whoCanCall = CallWhoCanCall.HOME, quiet = false,
      quietMode = CallQuietMode.BLOCK, dropInsOn = true, dropInFromCaller = DropInPolicy.CHIME, busy = busy()))

  @Test fun anotherAppsCallTurnsAwayCallsAndPermittedDropIns() {
    `when`(audio.mode).thenReturn(AudioManager.MODE_IN_COMMUNICATION)
    for (kind in listOf(CallKind.CALL, CallKind.DROP_IN)) {
      val decision = decide(kind)
      assertEquals(IncomingDecision.Reject(CallReply.BUSY), decision)
      val step = CallMachine.reduce(CallState(), CallEvent.Incoming(ring, kitchen, kind, true, "192.168.1.20", 8723, decision, 1_000L))
      assertNull("nothing opens or rings", step.state.call)
      assertEquals(listOf(CallEffect.SendReply(ring, kitchen.deviceId, CallReply.BUSY),
          CallEffect.Log(CallHistory.missed(ring, kitchen, kind, 1_000L, CallEndReason.BUSY))), step.effects)
    }
  }

  @Test fun itIsFreeAgainOnceThatCallIsOver() {
    `when`(audio.mode).thenReturn(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_NORMAL)
    assertTrue(busy())
    assertFalse(busy())
    assertEquals(IncomingDecision.Ring(false), decide(CallKind.CALL))
    assertEquals(IncomingDecision.Countdown, decide(CallKind.DROP_IN))
  }

  @Test fun ourOwnCallIsBusyForOthersButNotForItsOwnRepeatedRing() {
    `when`(audio.mode).thenReturn(AudioManager.MODE_IN_COMMUNICATION)
    assertFalse(busy(ours = ring))
    `when`(audio.mode).thenReturn(AudioManager.MODE_NORMAL)
    assertTrue(busy(ours = "fedcba9876543210"))
  }

  @Test fun anotherAppsRingingCallIsBusyToo() {
    `when`(audio.mode).thenReturn(AudioManager.MODE_RINGTONE)
    assertTrue(busy())
    assertTrue("a routine waits as well", RoutineScheduler.inCall(context))
  }

  @Test fun theMomentAfterOurOwnCallIsNotBusy() {
    `when`(audio.mode).thenReturn(AudioManager.MODE_IN_COMMUNICATION)
    CallInProgress.follow(CallState())
    try {
      CallAudio.held = true
      assertFalse("ours, about to be given back", busy())
      CallAudio.giveBack(audio, speaker = false)
      assertTrue("whatever holds it now is another app's", busy())
    } finally { CallAudio.held = false }
  }

  @Test fun ourCallNeverKeepsAnotherAppsCallModeAsItsOwn() {
    `when`(audio.mode).thenReturn(AudioManager.MODE_IN_COMMUNICATION)
    CallAudio.giveBack(audio, speaker = false)
    Mockito.verify(audio).mode = AudioManager.MODE_NORMAL
  }
}
