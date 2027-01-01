/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Intent
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallScreenOffTest {
  @Test fun aLateMessageFromBeforeTheCallDoesNotEndIt() =
      assertFalse(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = true))

  @Test fun theScreenTurnedOffDuringACallEndsIt() = assertTrue(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = false))

  @Test fun afterAnIgnoredMessageTheNextRealOneStillCounts() {
    assertFalse(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = true))
    assertTrue(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = false))
  }

  @Test fun anUnknownScreenEndsTheCall() = assertTrue(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = null))

  @Test fun theScreenComingOnNeverEndsIt() {
    assertFalse(CallScreenOff.ends(Intent.ACTION_SCREEN_ON, interactive = true))
    assertFalse(CallScreenOff.ends(Intent.ACTION_SCREEN_ON, interactive = false))
    assertFalse(CallScreenOff.ends(null, interactive = false))
  }

  /** What can light the screen again after somebody pressed power. The rule doesn't ask, so all give the same. */
  private val lights: Map<String, () -> Unit> = mapOf("the call itself" to {}, "a doorbell" to {}, "a timer" to {}, "an announcement" to {},
      "an alarm" to { AlarmRinging.started(0, "Work") }, "the sunrise light" to { WakeLightState.started(20, true) })

  @After fun clear() { AlarmRinging.dismissForTest(); WakeLightState.ended() }

  private val ringing = ActiveCall("0123456789abcdef", CallContact("22222222-2222-2222-2222-222222222222", "Kitchen"),
      CallDirection.INCOMING, CallKind.CALL, true, CallPhase.RINGING, 0L, 0L, cameraOn = false)
  private val calls: Map<String, ActiveCall> = mapOf(
      "ringing" to ringing,
      "drop-in that asks" to ringing.copy(kind = CallKind.DROP_IN),
      "drop-in counting down" to ringing.copy(kind = CallKind.DROP_IN, phase = CallPhase.COUNTDOWN),
      "automatic answer" to ringing.copy(autoAnswerAtMs = 10_000L),
      "outgoing, dialing" to ringing.copy(direction = CallDirection.OUTGOING, phase = CallPhase.DIALING),
      "outgoing, ringing" to ringing.copy(direction = CallDirection.OUTGOING),
      "being connected" to ringing.copy(phase = CallPhase.CONNECTING),
      "answered" to ringing.copy(phase = CallPhase.LIVE))

  /** The call, then the age of its page: 0.5, 2.9, 3.1 and 60 s. E: the call ends, -: the message is old. */
  @Test fun whatALateScreenOffDoesToACall() {
    val table = """
      ringing                 -  -  E  E
      drop-in that asks       -  -  E  E
      drop-in counting down   E  E  E  E
      automatic answer        E  E  E  E
      outgoing, dialing       E  E  E  E
      outgoing, ringing       E  E  E  E
      being connected         E  E  E  E
      answered                E  E  E  E
    """.trimIndent().lines().map { it.split(Regex(" {2,}")) }
    assertEquals(calls.keys.toList(), table.map { it.first() })
    val wrong = mutableListOf<String>()
    for ((light, on) in lights) {
      clear(); on()
      for (row in table) for ((ms, expected) in listOf(500L, 2_900L, 3_100L, 60_000L).zip(row.drop(1))) {
        fun ends(lit: Boolean?, stopped: Boolean = false) = if (CallScreenOff.endsCall(Intent.ACTION_SCREEN_OFF, lit, stopped, ms,
                CallUnderWaking.waitsForPerson(calls.getValue(row.first())))) "E" else "-"
        val at = "$light lit the screen, ${row.first()}, page $ms ms old"
        if (ends(lit = true) != expected) wrong += at
        assertEquals("$at, and dark again", "E", ends(lit = false))
        assertEquals("$at, unknown", "E", ends(lit = null))
        assertEquals("$at, page stopped", "E", ends(lit = true, stopped = true))
      }
    }
    assertEquals(emptyList<String>(), wrong)
  }

  @Test fun aPageWhoseAgeMakesNoSenseIsNotYoung() =
      assertTrue(CallScreenOff.endsCall(Intent.ACTION_SCREEN_OFF, true, false, pageAgeMs = -1L, waitsForPerson = true))

  /** Somebody switched the screen off on a drop-in: the other side hears that it was not taken. */
  @Test fun aDropInThatEndsSoIsToldAsDeclined() {
    val step = CallMachine.reduce(CallState(call = calls.getValue("drop-in counting down")), CallEvent.Left(1_000L))
    assertEquals(null, step.state.call)
    assertTrue("${step.effects}", CallEffect.SendReply(ringing.id, ringing.peer.deviceId, CallReply.DECLINED) in step.effects)
    assertFalse("${step.effects}", step.effects.any { it is CallEffect.StartMedia })
  }

  /** An alarm lights the screen: that is a screen-on message, or none. */
  @Test fun anAlarmAloneNeverHangsUp() {
    AlarmRinging.started(0, "Work")
    for (action in listOf(Intent.ACTION_SCREEN_ON, null)) for (stopped in listOf(false, true)) for (waits in listOf(false, true))
      assertFalse("$action", CallScreenOff.endsCall(action, true, stopped, 60_000L, waits))
  }

  /** The page needs a running Android: that it asks for these facts when the message arrives is read from the source. */
  @Test fun theCallPageAsksWhenTheMessageArrives() {
    val receive = receiveOf("CallActivity.kt")
    for (fact in listOf("PowerManager::class.java)?.isInteractive, stopped, age", "SystemClock.elapsedRealtime() - startedAtMs",
        "CallScreenOff.endsCall(intent.action", "CallUnderWaking.waitsForPerson(Calling.state.value.call)")) assertTrue(fact, fact in receive)
    val page = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }.resolve("CallActivity.kt").readText()
    assertTrue("startedAtMs = SystemClock.elapsedRealtime()" in page.substringAfter("override fun onStart()").substringBefore("\n  }\n"))
  }

  @Test fun powerAlwaysEndsAVideoMessageBeingMade() {
    for (lit in listOf(true, false, null))
      assertTrue("lit $lit", CallScreenOff.endsMessage(Intent.ACTION_SCREEN_OFF, lit, making = true))
  }

  @Test fun aVideoMessageBeingPlayedStaysOnlyOnALitScreen() {
    assertFalse("the message is old", CallScreenOff.endsMessage(Intent.ACTION_SCREEN_OFF, interactive = true, making = false))
    for (lit in listOf(false, null)) assertTrue("lit $lit", CallScreenOff.endsMessage(Intent.ACTION_SCREEN_OFF, lit, making = false))
  }

  @Test fun theScreenComingOnNeverEndsAVideoMessage() {
    for (making in listOf(true, false)) for (lit in listOf(true, false, null)) for (action in listOf(Intent.ACTION_SCREEN_ON, null))
      assertFalse("$action $lit $making", CallScreenOff.endsMessage(action, lit, making))
  }

  @Test fun theMessagePageAsksWhenTheMessageArrives() {
    val receive = receiveOf("CallMessageActivity.kt")
    assertTrue("PowerManager::class.java)?.isInteractive" in receive)
    assertTrue("CallScreenOff.endsMessage(intent.action, interactive, making = composer != null)" in receive)
    assertTrue("camera and microphone close at once", "closeComposer()" in receive.substringBefore("finish()\n"))
  }

  private fun receiveOf(file: String): String {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }
    return File(root, file).readText().substringAfter("override fun onReceive(").substringBefore("\n  }\n")
  }
}
