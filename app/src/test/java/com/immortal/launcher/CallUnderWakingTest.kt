/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** An alarm over a room call: the call goes on without its camera, and its page comes back. */
class CallUnderWakingTest {
  private val device = AlarmTestDevice()
  private val kitchen = CallContact("22222222-2222-2222-2222-222222222222", "Kitchen")
  private val den = CallContact("33333333-3333-3333-3333-333333333333", "Den")
  private val live = ActiveCall("0123456789abcdef", kitchen, CallDirection.INCOMING, CallKind.CALL, true, CallPhase.LIVE, 0L, 0L,
      cameraOn = true)
  private val ringing = live.copy(phase = CallPhase.RINGING)
  private var hungUp = 0

  @Before fun fresh() { CallUnderWaking.resetForTest(); CallUnderWaking.hangUp = { hungUp++; now(null) } }
  @After fun clear() {
    CallUnderWaking.resetForTest(); AlarmRinging.dismissForTest(); WakeLightState.ended()
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Main) }
    SunriseReceiver.clock = MonotonicMs::now
    SunriseReceiver.waits = false
  }

  private fun now(call: ActiveCall?) { CallNow.flow.value = CallState(call = call) }
  private fun reduce(call: ActiveCall, e: CallEvent) = CallMachine.reduce(CallState(call = call), e)

  /** The ring page opens over [call] and the call page stops. */
  private fun cover(call: ActiveCall = live) {
    now(call)
    AlarmRinging.started(0, "Work")
    CallUnderWaking.pageStarted()
    assertTrue(CallUnderWaking.keeps(call))
    now(call.copy(covered = true))
  }

  @Test fun onlyAnAlarmPageInFrontKeepsTheCall() = device.use {
    assertFalse("Home or another app", CallUnderWaking.keeps(live))
    AlarmRinging.started(0, "Work")
    assertFalse("it rings, but something else covers the call", CallUnderWaking.keeps(live))
    CallUnderWaking.pageStarted()
    assertTrue(CallUnderWaking.keeps(live))
    assertTrue("one still ringing can be answered afterwards", CallUnderWaking.keeps(ringing))
    AlarmRinging.dismissForTest()
    assertFalse("no longer ringing", CallUnderWaking.keeps(live))
    WakeLightState.started(20, true)
    assertFalse("the sunrise light says nothing about an open microphone", CallUnderWaking.keeps(live))
  }

  /** The order on a Portal: the hint, Home's onResume (the ring comes back), and only then the call page's onStop. */
  @Test fun homeFromTheCallPageEndsTheCallAlthoughTheRingComesBack() = device.use {
    now(live)
    AlarmRinging.started(0, "Work")
    CallUnderWaking.callPageShown()
    CallUnderWaking.callPageLeft()
    assertTrue(ScreenOwner.reclaim(context))
    CallUnderWaking.pageStarted()
    assertFalse(CallUnderWaking.keeps(live))
    assertNotNull("the alarm rings on", AlarmRinging.current())
  }

  @Test fun homeFromTheCallPageEndsTheCallUnderTheSunriseLightToo() = device.use {
    now(live)
    WakeLightState.started(20, true)
    CallUnderWaking.callPageShown()
    CallUnderWaking.callPageLeft()
    assertTrue(ScreenOwner.reclaim(context))
    assertFalse(CallUnderWaking.keeps(live))
  }

  @Test fun anAlarmAfterAPermissionQuestionOrAnEarlierCallKeepsTheCall() = device.use {
    CallUnderWaking.callPageLeft()
    CallUnderWaking.callPageShown()
    cover()
  }

  /** Without the flag Android sends the leave hint for the alarm as well, and every alarm would end the call. */
  @Test fun theRingPageOpensAsNobodysDoing() = device.use {
    val intent = AlarmRingActivity.intent(context, AlarmRinging.started(0, "Work"))
    Mockito.verify(intent).addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
  }

  @Test fun theCallPageComesBackWhenTheAlarmStopsWhileTheLightIsOn() = device.use {
    cover()
    WakeLightState.started(20, true)
    AlarmRinging.dismiss(context)
    assertEquals(listOf("activity"), effects)
    assertEquals(0, hungUp)
  }

  @Test fun aCallThatWouldAnswerItselfUnseenIsNotKept() = device.use {
    AlarmRinging.started(0, "Work")
    CallUnderWaking.pageStarted()
    assertFalse(CallUnderWaking.keeps(ringing.copy(autoAnswerAtMs = 10_000L)))
    assertFalse(CallUnderWaking.keeps(live.copy(kind = CallKind.DROP_IN, phase = CallPhase.COUNTDOWN)))
  }

  @Test fun theCameraPausesTheSoundGoesOnAndBothSidesAreTold() {
    val call = live.copy(legs = listOf(CallLeg(den, LegPhase.LIVE, 0L, offerer = false)))
    val under = reduce(call, CallEvent.Covered(true))
    val hidden = under.state.call!!
    assertTrue("what the person chose stays", hidden.cameraOn && hidden.micOn)
    assertEquals(listOf(CallEffect.SetCamera(false), CallEffect.SendMediaState(call.id, kitchen.deviceId, false, true),
        CallEffect.SendMediaState(call.id, den.deviceId, false, true)), under.effects)
    assertTrue("told once", reduce(hidden, CallEvent.Covered(true)).effects.isEmpty())
    val back = reduce(hidden, CallEvent.Covered(false))
    assertEquals(call, back.state.call)
    assertEquals(listOf(CallEffect.SetCamera(true), CallEffect.SendMediaState(call.id, kitchen.deviceId, true, true),
        CallEffect.SendMediaState(call.id, den.deviceId, true, true)), back.effects)
  }

  @Test fun theCameraNeverOpensUnderTheAlarmNorComesBackIfItWasOff() {
    val off = live.copy(cameraOn = false)
    assertTrue(reduce(off, CallEvent.Covered(true)).effects.isEmpty())
    assertTrue(reduce(off.copy(covered = true), CallEvent.Covered(false)).effects.isEmpty())
    assertTrue(CallEffect.SetCamera(false) in reduce(off.copy(covered = true), CallEvent.ToggleCamera).effects)
  }

  @Test fun aCallAnsweredOrJoinedUnderTheAlarmConnectsWithoutItsCamera() {
    val out = ringing.copy(direction = CallDirection.OUTGOING, covered = true)
    val step = reduce(out, CallEvent.RemoteAccepted(out.id, kitchen.deviceId, 5_000L))
    val answered = step.state.call!!
    assertEquals(CallPhase.CONNECTING, answered.phase)
    assertEquals(listOf(CallEffect.SendMediaState(out.id, kitchen.deviceId, false, true)), step.effects)
    assertTrue(CallCapture.allowed(foreground = false, call = answered))
    assertFalse("camera", answered.cameraLive)
    val joined = reduce(live.copy(covered = true), CallEvent.RemoteJoin(live.id, kitchen.deviceId, den, 5_000L)).state.call!!
    assertEquals(LegPhase.JOINING, joined.leg(den.deviceId)?.phase)
    assertTrue(CallCapture.allowed(foreground = false, call = joined))
  }

  @Test fun withoutItsPageOrAnAlarmOverItACallOpensNothing() {
    assertFalse(CallCapture.allowed(foreground = false, call = live))
    assertFalse(CallCapture.allowed(foreground = false, call = null))
    assertTrue(CallCapture.allowed(foreground = true, call = live))
    val out = ringing.copy(direction = CallDirection.OUTGOING)
    assertTrue(reduce(out, CallEvent.RemoteAccepted(out.id, kitchen.deviceId, 5_000L)).effects.isEmpty())
  }

  @Test fun theCallPageComesBackWhenTheAlarmIsStopped() = device.use {
    cover()
    AlarmRinging.dismiss(context)
    assertEquals(listOf("activity"), effects)
    now(live) // Android starts the call page, which uncovers the call, before it stops the ring page
    CallUnderWaking.pageStopped(finishing = true, rebuilding = false)
    assertEquals(0, hungUp)
  }

  @Test fun theCallPageComesBackAfterASnoozeAndARingNobodyAnswered() = device.use {
    cover()
    AlarmRinging.snooze(context)
    assertEquals(1, effects.count { it == "activity" })
    AlarmRinging.unanswered(context, AlarmRinging.started(0, "Work"))
    assertEquals(2, effects.count { it == "activity" })
  }

  @Test fun leavingTheAlarmPageForHomeOrADarkScreenEndsTheCall() = device.use {
    cover()
    CallUnderWaking.pageStopped(finishing = false, rebuilding = false)
    assertEquals(1, hungUp)
  }

  @Test fun aDarkScreenIsStillNoticedWhileTheCallIsCovered() {
    val seen = mutableListOf<String>()
    val watch = CallScreenWatch({ seen += "on" }, { seen += "off" })
    watch.pageStarted()
    watch.pageStopped(covered = true)
    assertEquals(listOf("on"), seen)
    watch.pageStarted() // the page is back
    assertEquals("not twice", listOf("on"), seen)
    watch.pageStopped(covered = false)
    watch.end()
    assertEquals(listOf("on", "off"), seen)
    watch.pageStarted()
    watch.pageStopped(covered = true)
    watch.end() // hung up from the ring page
    assertEquals(listOf("on", "off", "on", "off"), seen)
  }

  @Test fun turningThePortalOrASecondRingKeepsTheCall() = device.use {
    cover()
    CallUnderWaking.pageStopped(finishing = false, rebuilding = true)
    CallUnderWaking.pageStarted()
    CallUnderWaking.pageStopped(finishing = true, rebuilding = false)
    assertEquals(0, hungUp)
    AlarmRinging.dismiss(context)
    assertEquals("no page ever came for the second ring", 1, hungUp)
  }

  @Test fun theBriefingDoesNotOpenOverACall() = device.use {
    put("immortal_briefing", "enabled" to true, "trigger" to "alarm")
    now(live)
    BriefingLauncher.afterWake(context)
    assertTrue(effects.isEmpty())
  }

  @Test fun theSunriseLightWaitsForTheEndOfACall() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    now(live)
    sunrise()
    assertNull(WakeLightState.current())
    assertTrue(effects.isEmpty())
    assertNotNull("tomorrow's is armed", ledger().armed[WakeLightState.LEDGER_ID])
    now(null)
    assertNotNull(WakeLightState.current())
    assertTrue("activity" in effects)
    assertTrue(ledger().missed.isEmpty())
  }

  @Test fun theSunriseLightWaitsForARingAndTheCallItBecomes() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    now(ringing)
    sunrise()
    assertNull(WakeLightState.current())
    now(null)
    assertNotNull("nobody answered", WakeLightState.current())
    WakeLightState.ended()
    now(ringing)
    sunrise()
    now(live)
    assertNull("somebody answered", WakeLightState.current())
    now(null)
    assertNotNull(WakeLightState.current())
  }

  @Test fun aSunriseLightWhoseRampPassedDuringTheCallIsReportedAsMissed() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    var time = 1_000L
    SunriseReceiver.clock = { time }
    now(live)
    sunrise()
    time += SunriseConfig.load(context).rampMinutes * 60_000L
    now(null)
    assertNull(WakeLightState.current())
    assertTrue(effects.isEmpty())
    assertEquals(listOf(WakeLightState.LEDGER_ID), ledger().missed.map { it.id })
  }

  @Test fun noLightFollowsACallWhileAnAlarmRings() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    now(live)
    sunrise()
    AlarmRinging.started(0, "Work")
    now(null)
    assertNull(WakeLightState.current())
    assertTrue(ledger().missed.isEmpty())
  }

  @Test fun aLightTurnedOffDuringTheCallStaysOff() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    now(live)
    sunrise()
    SunriseConfig.setEnabled(context, false)
    now(null)
    assertNoLight()
  }

  @Test fun aLightForOneMorningStillComesAfterTheCall() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    now(live)
    sunrise(days = emptySet())
    assertFalse("used up", SunriseConfig.load(context).enabled)
    now(null)
    assertNotNull(WakeLightState.current())
  }

  @Test fun aLightWhoseSettingsAreDamagedDuringTheCallStillComes() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    now(live)
    sunrise()
    put("immortal_sunrise")
    now(null)
    assertNotNull(WakeLightState.current())
  }

  @Test fun noLightFollowsAnAlarmStoppedDuringTheCall() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    now(live)
    sunrise()
    AlarmRinging.started(0, "Work")
    AlarmRinging.dismiss(context)
    now(live) // the call goes on
    assertNull(ledger().lightWaiting)
    now(null)
    assertNoLight()
  }

  @Test fun aLightThatJoinsNearTheEndOfItsRampHasNoChime() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    val end = MonotonicMs.now()
    for ((minutes, chimes) in listOf(5 to true, 16 to false, 18 to false)) { // of 20; the chime is due after 17
      WakeLightState.ended()
      SunriseReceiver.clock = { end - minutes * 60_000L }
      now(live)
      sunrise()
      SunriseReceiver.clock = { end }
      now(null)
      val light = checkNotNull(WakeLightState.current())
      assertEquals("$minutes minutes late", chimes, WakeLightState.takeChime(light, 0.95f))
    }
  }

  @Test fun aLightThatComesOnTimeKeepsItsChimeHoweverShortItsRamp() {
    assertTrue(WakeLightState.takeChime(WakeLightState.started(1, chime = true), 0.95f))
  }

  @Test fun aRestartWhileTheLightWaitsLeavesAMissedNotice() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    now(live)
    sunrise()
    AlarmScheduler.recover(context) // the clock was set: nothing is lost
    assertTrue(ledger().missed.isEmpty())
    assertNotNull(ledger().lightWaiting)
    reboot()
    AlarmScheduler.recover(context)
    AlarmScheduler.recover(context)
    now(null)
    assertNull(WakeLightState.current())
    assertEquals(listOf(WakeLightState.LEDGER_ID), ledger().missed.map { it.id })
    assertNull(ledger().lightWaiting)
  }

  @Test fun aRestartReportsNoLightThatWasTurnedOff() = device.use {
    SunriseReceiver.waiting = { CoroutineScope(Dispatchers.Unconfined) }
    now(live)
    sunrise()
    SunriseConfig.setEnabled(context, false)
    reboot()
    AlarmScheduler.recover(context)
    now(null)
    assertNoLight()
  }

  private fun AlarmTestDevice.assertNoLight() {
    assertNull(WakeLightState.current())
    assertTrue(ledger().missed.isEmpty())
    assertNull(ledger().lightWaiting)
  }

  private fun AlarmTestDevice.sunrise(days: Set<String> = setOf("1", "2", "3", "4", "5", "6", "7")) {
    put("immortal_sunrise", "enabled" to true, "hour" to 7, "minute" to 0, "days" to days)
    val fire = Mockito.mock(Intent::class.java)
    `when`(fire.action).thenReturn(SunriseScheduler.ACTION_FIRE)
    `when`(fire.getLongExtra(AlarmLateness.EXTRA_DUE, 0L)).thenReturn(System.currentTimeMillis())
    SunriseReceiver().onReceive(context, fire)
  }
}
