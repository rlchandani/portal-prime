/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.media.AudioManager
import com.immortal.launcher.SleepScheduler.RestNow
import java.io.File
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** Turning the screen off ends a call: the night, the sleep timer and the idle screen-off wait for it, but not for ever. */
class CallKeepsScreenTest {
  private val device = AlarmTestDevice()
  private val minuteMs = 60_000L
  private var calls = CallState()

  @Before @After fun hangUp() {
    calls = CallState()
    CallInProgress.follow(calls)
    // A touch counts for 4 s for every test in this process; the next one starts untouched.
    SleepScheduler::class.java.getDeclaredField("lastUserWakeAt").apply { isAccessible = true }.setLong(null, 0L)
  }

  private fun ring(id: String) {
    calls = CallMachine.reduce(calls, CallEvent.Dial(id, CallContact("kitchen", "Kitchen"), CallKind.CALL, video = true, now = 1_000L)).state
    CallInProgress.follow(calls)
    assertEquals(id, CallInProgress.id)
  }

  /** The other room answers and the call connects. */
  private fun answered(id: String) {
    for (event in listOf(CallEvent.RemoteAccepted(id, "kitchen", 2_000L), CallEvent.MediaUp(id, 3_000L)))
      calls = CallMachine.reduce(calls, event).state
    CallInProgress.follow(calls)
    assertTrue(CallInProgress.connected)
  }

  private fun AlarmTestDevice.audioMode(mode: Int) {
    val audio = Mockito.mock(AudioManager::class.java)
    `when`(context.getSystemService(AudioManager::class.java)).thenReturn(audio)
    `when`(audio.mode).thenReturn(mode)
  }

  /** "Hey Jarvis" over Spotify leaves this set; nobody is in a call. [metaHome]: Calls opened Meta's own home instead. */
  private fun withLeftoverHandoff(metaHome: Boolean = false, minutesAgo: Long = 1, block: () -> Unit) {
    val before = Triple(DreamPolicy.bridgeAt, DreamPolicy.inStockHandoff, DreamPolicy.portalHomeHandoff)
    DreamPolicy.bridgeAt = System.currentTimeMillis() - minutesAgo * minuteMs
    DreamPolicy.inStockHandoff = true
    DreamPolicy.portalHomeHandoff = metaHome
    try { block() } finally {
      DreamPolicy.bridgeAt = before.first; DreamPolicy.inStockHandoff = before.second; DreamPolicy.portalHomeHandoff = before.third
    }
  }

  private fun night(vararg more: Pair<String, Any?>) {
    val now = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
    device.put("immortal_screensaver", "enabled" to true, "overnight_enabled" to true, "overnight_night_clock" to false,
        "presence_mode" to FrameMode.ALWAYS_ON.name, "overnight_start_min" to Math.floorMod(now - 60, 1440),
        "overnight_end_min" to Math.floorMod(now + 60, 1440), *more)
  }

  private fun day(vararg more: Pair<String, Any?>) =
      device.put("immortal_screensaver", "enabled" to true, "overnight_enabled" to false, *more)

  private fun portal(block: AlarmTestDevice.() -> Unit) = device.use {
    elapsedMs += 24 * 60 * minuteMs // a touch of another test is long ago
    SleepScheduler.onScreenOn(context); SleepScheduler.onReturnedToApp(context)
    day(); interactive = false; SleepScheduler.onScreenOff(context); interactive = true // forgets a night an earlier test put off
    effects.clear()
    block()
    SleepScheduler.cancelSleepTimer(context); SleepScheduler.onReturnedToApp(context)
  }

  private fun AlarmTestDevice.idle() = armed.values.singleOrNull { it.action == SleepScheduler.ACTION_IDLE }

  /** Asks every five minutes, as the scheduler's own retries do, and returns the minutes until the screen changed. */
  private fun AlarmTestDevice.minutesUntilDark(ask: () -> Unit): Long {
    val start = elapsedMs
    repeat(100) {
      ask()
      if (effects.isNotEmpty()) return (elapsedMs - start) / minuteMs
      elapsedMs += 5 * minuteMs
    }
    throw AssertionError("the screen stayed on")
  }

  // ----- the night

  @Test fun theNightWaitsForARingingCallAndBeginsAfterIt() {
    for (clock in listOf(false, true)) {
      hangUp(); device.effects.clear()
      device.use {
        SleepScheduler.onScreenOn(context); effects.clear()
        night("overnight_night_clock" to clock)
        ring("night-$clock")
        SleepScheduler.onWindowStart(context)
        assertTrue("clock=$clock $effects", effects.isEmpty())
        hangUp()
        SleepScheduler.onWindowStart(context) // what the retry asks
        assertEquals(if (clock) listOf("wake", "activity") else listOf("lock"), effects)
        SleepScheduler.onLeftLauncher()
      }
    }
  }

  @Test fun theNightWaitsForACallOfAnotherApp() = portal {
    val audio = Mockito.mock(AudioManager::class.java)
    `when`(context.getSystemService(AudioManager::class.java)).thenReturn(audio)
    `when`(audio.mode).thenReturn(AudioManager.MODE_IN_COMMUNICATION)
    night()
    SleepScheduler.onWindowStart(context)
    assertTrue("$effects", effects.isEmpty())
    `when`(audio.mode).thenReturn(AudioManager.MODE_NORMAL)
    SleepScheduler.onWindowStart(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun theNightWaitsForARingingCallOfAnotherApp() = portal {
    audioMode(AudioManager.MODE_RINGTONE)
    night()
    SleepScheduler.onWindowStart(context)
    assertTrue("$effects", effects.isEmpty())
  }

  @Test fun aHandoffLeftFromJarvisDoesNotHoldTheNight() = portal {
    night()
    withLeftoverHandoff { SleepScheduler.onWindowStart(context) }
    assertEquals(listOf("lock"), effects)
  }

  /** A Messenger or WhatsApp call there doesn't always set the audio mode. */
  @Test fun metasOwnHomeHoldsTheNightUpToTheTimeLimit() = portal {
    night()
    withLeftoverHandoff(metaHome = true) {
      assertEquals(SleepScheduler.MAX_CALL_WAIT_MS / minuteMs, minutesUntilDark { SleepScheduler.onWindowStart(context) })
    }
    assertEquals(listOf("lock"), effects)
  }

  @Test fun anOldHandoffToMetasHomeDoesNotHoldTheNight() = portal {
    night()
    withLeftoverHandoff(metaHome = true, minutesAgo = 24 * 60) { SleepScheduler.onWindowStart(context) }
    assertEquals(listOf("lock"), effects)
  }

  @Test fun theTimeLimitNeverCutsAConnectedCall() = portal {
    night()
    ring("long")
    SleepScheduler.onWindowStart(context)
    answered("long")
    repeat(36) { // three hours
      elapsedMs += 5 * minuteMs
      SleepScheduler.onWindowStart(context)
    }
    assertTrue("$effects", effects.isEmpty())
    hangUp()
    SleepScheduler.onWindowStart(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun anotherAppsCallStillHasTheTimeLimit() = portal {
    audioMode(AudioManager.MODE_IN_COMMUNICATION)
    night()
    assertEquals(SleepScheduler.MAX_CALL_WAIT_MS / minuteMs, minutesUntilDark { SleepScheduler.onWindowStart(context) })
  }

  @Test fun aStuckCallDoesNotKeepTheScreenOnAllNight() = portal {
    night()
    ring("stuck-night")
    assertEquals(SleepScheduler.MAX_CALL_WAIT_MS / minuteMs, minutesUntilDark { SleepScheduler.onWindowStart(context) })
    assertEquals(listOf("lock"), effects)
  }

  @Test fun theNextCallIsWaitedForAfresh() = portal {
    night()
    ring("first")
    SleepScheduler.onWindowStart(context)
    hangUp() // nothing asks between the two calls
    elapsedMs += 24 * 60 * minuteMs
    ring("second")
    SleepScheduler.onWindowStart(context)
    assertTrue("$effects", effects.isEmpty())
  }

  /** A call at bedtime, hung up; then Home and from there an app. */
  private fun AlarmTestDevice.appAfterTheCall(clock: Boolean) {
    night("overnight_night_clock" to clock)
    ring("bedtime-$clock")
    SleepScheduler.onWindowStart(context)
    hangUp()
    SleepScheduler.onReturnedToLauncher(context)
    SleepScheduler.onLeftLauncher()
  }

  @Test fun theNightBeginsOnceTheAppOpenedAfterTheCallIsNoLongerUsed() = portal {
    for (clock in listOf(false, true)) {
      interactive = true; effects.clear()
      appAfterTheCall(clock)
      SleepScheduler.onScreenOff(context) // stale: the panel is lit again
      assertTrue("the app is in use: $effects", effects.isEmpty())
      interactive = false
      SleepScheduler.onScreenOff(context)
      val begun = if (clock) listOf("wake", "activity") else listOf("lock")
      assertEquals(begun, effects)
      SleepScheduler.onScreenOff(context)
      assertEquals("once", begun, effects)
    }
  }

  @Test fun aNightPutOffForACallIsForgottenInTheMorning() = portal {
    appAfterTheCall(clock = true)
    day()
    interactive = false
    SleepScheduler.onScreenOff(context)
    night("overnight_night_clock" to true)
    SleepScheduler.onScreenOff(context)
    assertTrue("$effects", effects.isEmpty())
  }

  @Test fun aScreenThatGoesOffAtNightWithoutACallStaysOff() = portal {
    night("overnight_night_clock" to true)
    interactive = false
    SleepScheduler.onScreenOff(context)
    assertTrue("$effects", effects.isEmpty())
  }

  @Test fun withoutACallTheNightBeginsAtOnce() = portal {
    night()
    SleepScheduler.onWindowStart(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun anAlarmAndTheIntercomComeBeforeTheCall() {
    assertEquals(RestNow.WAKING_FIRST, SleepScheduler.classifyRest(waking = true, intercomLive = false, callLive = true))
    assertEquals(RestNow.INTERCOM_FIRST, SleepScheduler.classifyRest(waking = false, intercomLive = true, callLive = true))
    assertEquals(RestNow.CALL_FIRST, SleepScheduler.classifyRest(waking = false, intercomLive = false, callLive = true))
  }

  // ----- an alarm over a call, at night

  /** A connected call at night, its page under a ringing alarm. */
  private fun AlarmTestDevice.ringOverACall(clock: Boolean): AlarmRinging.Ring {
    val id = "alarm-$clock"
    ring(id); answered(id)
    CallNow.flow.value = calls
    night("overnight_night_clock" to clock)
    val ring = AlarmRinging.started(0, "Work")
    SleepScheduler.onWakingStarted(context)
    CallUnderWaking.pageStarted()
    assertTrue(CallUnderWaking.keeps(calls.call))
    CallNow.flow.value = CallMachine.reduce(calls, CallEvent.Covered(true)).state
    return ring
  }

  @Test fun theNightWaitsForTheCallWhenTheAlarmOverItIsStoppedOrNobodyAnswers() {
    for (clock in listOf(false, true)) for (answered in listOf(true, false)) try {
      device.use {
        SleepScheduler.onScreenOn(context); SleepScheduler.onReturnedToApp(context); effects.clear()
        val ring = ringOverACall(clock)
        SleepScheduler.onWindowStart(context) // due during the ring
        if (answered) AlarmRinging.dismiss(context) else AlarmRinging.unanswered(context, ring)
        assertEquals("only the call page: clock=$clock answered=$answered", listOf("activity"), effects)
        SleepScheduler.onWindowStart(context) // the session is over
        assertEquals(listOf("activity"), effects)
        hangUp()
        SleepScheduler.onWindowStart(context)
        assertEquals(listOf("activity") + if (clock) listOf("wake", "activity") else listOf("lock"), effects)
        SleepScheduler.onLeftLauncher()
      }
    } finally { CallUnderWaking.resetForTest(); hangUp() }
  }

  @Test fun nothingElseDarkensTheNightUnderACall() = portal {
    night()
    ring("dream")
    assertTrue("a stray dream stop", SleepScheduler.handleRedreamDuringOvernight(context))
    SleepScheduler.darkenForWindow(context)
    assertTrue("$effects", effects.isEmpty())
    hangUp()
    SleepScheduler.darkenForWindow(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun theMorningFrameDoesNotOpenOverARingingCall() = portal {
    night("overnight_night_clock" to false)
    interactive = false
    ring("morning")
    AlarmRinging.started(0, "Work")
    SleepScheduler.onWakingStarted(context)
    day("overnight_enabled" to true, "presence_mode" to FrameMode.ALWAYS_ON.name,
        "overnight_start_min" to minuteFromNow(-120), "overnight_end_min" to minuteFromNow(-1))
    SleepScheduler.onWindowEnd(context)
    AlarmRinging.dismissForTest()
    SleepScheduler.onWakingEnded(context, attended = false)
    assertTrue("$effects", effects.isEmpty())
  }

  private fun minuteFromNow(delta: Int): Int = Calendar.getInstance().let {
    Math.floorMod(it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) + delta, 1440)
  }

  // ----- the sleep timer

  private fun timer() = day("sleep_timer_enabled" to true, "pause_audio_on_sleep" to false, "close_app_on_sleep" to false)

  @Test fun theSleepTimerWaitsForACallAndGoesOffAfterIt() = portal {
    timer()
    ring("timer")
    SleepScheduler.onSleepTimerElapsed(context)
    assertTrue("$effects", effects.isEmpty())
    assertTrue("asked again later", SleepScheduler.sleepTimerEndsAtMs > System.currentTimeMillis())
    assertTrue(armed.values.any { it.action == SleepScheduler.ACTION_SLEEP_TIMER })
    hangUp()
    SleepScheduler.onSleepTimerElapsed(context)
    assertEquals(listOf("lock"), effects)
    assertEquals(0L, SleepScheduler.sleepTimerEndsAtMs)
  }

  private fun AlarmTestDevice.touched() = SleepScheduler.onInteraction(context)

  private fun AlarmTestDevice.timerAsksAgain(why: String) {
    SleepScheduler.onSleepTimerElapsed(context)
    assertTrue("$why: $effects", effects.isEmpty())
    assertTrue(why, SleepScheduler.sleepTimerEndsAtMs > System.currentTimeMillis())
    elapsedMs += 5 * minuteMs
  }

  private fun AlarmTestDevice.timerEnds() {
    SleepScheduler.onSleepTimerElapsed(context)
    assertEquals(listOf("lock"), effects)
    assertEquals(0L, SleepScheduler.sleepTimerEndsAtMs)
  }

  @Test fun theSleepTimerWaitsWhileThePortalIsTouchedAfterACall() = portal {
    elapsedMs += 10 * 24 * 60 * minuteMs // so that these touches are never recent for another test
    timer()
    ring("touched-after")
    timerAsksAgain("ringing")
    hangUp()
    repeat(3) {
      elapsedMs -= minuteMs; touched(); elapsedMs += minuteMs
      timerAsksAgain("touched a minute ago")
    }
    timerEnds()
  }

  @Test fun theSleepTimerLeavesATimeAfterACallPeopleTalkedOn() = portal {
    timer()
    ring("talked"); answered("talked")
    timerAsksAgain("talking")
    hangUp()
    timerAsksAgain("just hung up")
    timerEnds()
  }

  @Test fun theSleepTimerLeavesATimeAfterACallOfAnotherApp() {
    for (mode in listOf(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_IN_CALL)) {
      device.effects.clear()
      portal {
        timer()
        audioMode(mode)
        timerAsksAgain("talking, mode $mode")
        audioMode(AudioManager.MODE_NORMAL)
        timerAsksAgain("just hung up, mode $mode")
        timerEnds()
      }
    }
  }

  @Test fun aRingOfAnotherAppThatNobodyAnsweredLeavesNoTime() = portal {
    timer()
    audioMode(AudioManager.MODE_RINGTONE)
    timerAsksAgain("ringing")
    audioMode(AudioManager.MODE_NORMAL)
    timerEnds()
  }

  /** Our call may set the audio mode before anybody answers. */
  @Test fun ourOwnRingingCallIsNoTalkWhateverTheAudioModeSays() = portal {
    timer()
    audioMode(AudioManager.MODE_IN_COMMUNICATION)
    ring("unanswered")
    timerAsksAgain("ringing")
    hangUp()
    audioMode(AudioManager.MODE_NORMAL)
    timerEnds()
  }

  @Test fun aCallAnsweredAndEndedBetweenTwoChecksCounts() = portal {
    timer()
    ring("short")
    timerAsksAgain("ringing")
    answered("short")
    hangUp()
    timerAsksAgain("just hung up")
    timerEnds()
  }

  @Test fun withoutACallATouchDoesNotHoldTheSleepTimer() = portal {
    elapsedMs += 20 * 24 * 60 * minuteMs
    timer()
    ring("earlier"); answered("earlier")
    timerAsksAgain("talking")
    hangUp()
    SleepScheduler.armSleepTimer(context) // a new timer knows nothing of that call
    touched()
    timerEnds()
  }

  @Test fun aHandoffLeftFromJarvisDoesNotHoldTheSleepTimer() = portal {
    timer()
    withLeftoverHandoff { SleepScheduler.onSleepTimerElapsed(context) }
    assertEquals(listOf("lock"), effects)
    assertEquals(0L, SleepScheduler.sleepTimerEndsAtMs)
  }

  @Test fun metasOwnHomeHoldsTheSleepTimer() = portal {
    timer()
    withLeftoverHandoff(metaHome = true) { SleepScheduler.onSleepTimerElapsed(context) }
    assertTrue("$effects", effects.isEmpty())
    SleepScheduler.onSleepTimerElapsed(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun theSleepTimerNeverCutsAConnectedCall() = portal {
    timer()
    ring("long-timer")
    answered("long-timer")
    repeat(36) {
      SleepScheduler.onSleepTimerElapsed(context)
      elapsedMs += 5 * minuteMs
    }
    assertTrue("$effects", effects.isEmpty())
  }

  @Test fun aStuckCallDoesNotSwallowTheSleepTimer() = portal {
    timer()
    ring("stuck-timer")
    assertEquals(SleepScheduler.MAX_CALL_WAIT_MS / minuteMs, minutesUntilDark { SleepScheduler.onSleepTimerElapsed(context) })
    assertEquals(listOf("lock"), effects)
  }

  // ----- the idle screen-off

  @Test fun anIdleCountFromBeforeTheCallNeitherEndsItNorDarkensWhatComesAfter() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    ring("idle")
    SleepScheduler.onCallShown(context)
    SleepScheduler.onIdleElapsed(context)
    assertTrue("$effects", effects.isEmpty())
    assertEquals("asked again later", elapsedMs + 5 * minuteMs, idle()?.atMs)
    hangUp()
    SleepScheduler.onIdleElapsed(context)
    assertTrue("no frame is up, someone just hung up: $effects", effects.isEmpty())
    assertNull(idle())
  }

  @Test fun aFrameAfterTheCallStartsItsOwnCount() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    SleepScheduler.onCallShown(context)
    SleepScheduler.onScreensaverStarted(context)
    assertEquals(elapsedMs + 30 * minuteMs, idle()?.atMs)
    SleepScheduler.onIdleElapsed(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun aStuckCallDoesNotSwitchTheIdleScreenOffOff() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    ring("stuck-idle")
    SleepScheduler.onCallShown(context)
    assertEquals(SleepScheduler.MAX_CALL_WAIT_MS / minuteMs, minutesUntilDark { SleepScheduler.onIdleElapsed(context) })
  }

  @Test fun aCallWithoutAnIdleCountStartsNone() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onCallShown(context)
    assertNull(idle())
  }

  @Test fun withoutACallTheIdleScreenOffIsAsBefore() = portal {
    day("idle_sleep_min" to 30)
    SleepScheduler.onScreensaverStarted(context)
    SleepScheduler.onIdleElapsed(context)
    assertEquals(listOf("lock"), effects)
    assertNull(idle())
  }

  // ----- where the call state comes from

  @Test fun theCardAfterACallIsNotACall() {
    ring("over")
    calls = CallMachine.reduce(calls, CallEvent.HangUp(2_000L)).state
    CallInProgress.follow(calls)
    assertNull(CallInProgress.id)
  }

  /** The calling runtime needs a Looper, so only its text can show that it reports each state. */
  @Test fun theCallingRuntimeReportsEveryState() {
    fun source(name: String) = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.exists() }.resolve(name).readText()
    val calling = source("Calling.kt")
    assertEquals(1, Regex("mutableState\\.value = ").findAll(calling).count())
    assertTrue("the state just written is the one reported, whatever it is called",
        Regex("""mutableState\.value = (\w+)\.state\s+CallInProgress\.follow\(\1\.state\)""").containsMatchIn(calling))
    val present = source("CallingEffects.kt").substringAfter("private fun present(")
    assertTrue("before the frame goes, and its count with it",
        present.indexOf("onCallShown") in 0 until present.indexOf("dismissForNavigation"))
  }
}
