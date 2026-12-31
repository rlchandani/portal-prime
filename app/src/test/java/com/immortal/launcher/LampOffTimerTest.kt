/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** "Off in 30 min": light, a minute of fading, then off; a touch, an alarm, a call and the sunrise light come first. */
class LampOffTimerTest {
  private val minute = 60_000L
  private var now = 5_000_000L
  private var first = false
  private var canSleep = true
  private val effects = mutableListOf<String>()
  private val lamp = LampOff(now = { now }, somethingFirst = { first },
      sleep = { effects += "sleep"; canSleep }, leave = { effects += "leave" }, stayLit = { effects += "lit" })

  @Before @After fun nothingElseIsOn() {
    AlarmRinging.dismissForTest()
    WakeLightState.ended()
    CriticalTakeover.set(null, false)
    RoutineScreenState.running = false
    CallInProgress.follow(CallState())
  }

  /** A critical alert moves cards and messages aside; here there are none, and no windows to draw them in. */
  private fun withoutCards(check: () -> Unit) {
    val cards = ScreenOwner.cards
    val messages = CriticalTakeover.messages
    ScreenOwner.cards = emptyList()
    CriticalTakeover.messages = { object : CriticalTakeover.Messages {
      override fun stepAside() = Unit
      override fun stepBack() = Unit
    } }
    try { check() } finally {
      ScreenOwner.cards = cards
      CriticalTakeover.messages = messages
    }
  }

  /** Lets [ms] go by as the lamp does: it looks again exactly when it said it would. */
  private fun pass(ms: Long) {
    val end = now + ms
    while (true) {
      val wait = lamp.step() ?: break
      if (now + wait > end) break
      now += wait
    }
    now = end
  }

  private fun level(brightness: Float = .9f) = lamp.level(brightness)

  // ----- the time itself

  @Test fun neverIsWhereEveryLampStarts() {
    assertEquals(LampOffTimer.NEVER, lamp.minutes)
    assertNull(lamp.step())
    now += 600 * minute
    assertNull(lamp.step())
    assertEquals(.9f, level(), 0f)
    assertFalse(lamp.touched())
    assertEquals(emptyList<String>(), effects)
  }

  @Test fun lightThenAMinuteOfFadingThenOff() {
    val timer = LampOffTimer().chosen(30, now)
    assertEquals(LampOffTimer.Phase.Light(29 * minute), timer.phase(now))
    assertEquals(LampOffTimer.Phase.Light(1L), timer.phase(now + 29 * minute - 1))
    assertEquals(LampOffTimer.Phase.Fading(0f), timer.phase(now + 29 * minute))
    assertEquals(LampOffTimer.Phase.Fading(.5f), timer.phase(now + 29 * minute + minute / 2))
    assertEquals(LampOffTimer.Phase.Off, timer.phase(now + 30 * minute))
  }

  @Test fun theFadeEndsAtTheLowestBrightnessAndNeverBrightens() {
    lamp.choose(15)
    pass(14 * minute)
    var before = level()
    assertEquals(.9f, before, .001f)
    repeat(11) {
      now += 5_000L
      assertTrue(level() < before)
      before = level()
      assertEquals("already at the lowest", LampOffTimer.LOWEST, level(LampOffTimer.LOWEST), .0001f)
    }
    now += 5_000L
    assertEquals(LampOffTimer.LOWEST, level(), 0f)
  }

  @Test fun theScreenSleepsOnceWhenTheTimeIsOver() {
    lamp.choose(30)
    pass(30 * minute - 1)
    assertEquals(emptyList<String>(), effects)
    pass(minute)
    assertEquals(listOf("sleep"), effects)
    pass(60 * minute)
    assertEquals(listOf("sleep"), effects)
  }

  @Test fun withoutTheRightToSleepTheLampIsLeft() {
    canSleep = false
    lamp.choose(15)
    pass(16 * minute)
    assertEquals(listOf("sleep", "leave"), effects)
    assertEquals(LampOffTimer.NEVER, lamp.minutes)
  }

  @Test fun neverChosenAgainStopsTheTime() {
    lamp.choose(15)
    pass(14 * minute + 30_000L)
    lamp.choose(LampOffTimer.NEVER)
    assertEquals(.9f, level(), 0f)
    pass(60 * minute)
    assertEquals(emptyList<String>(), effects)
  }

  // ----- a hand

  @Test fun aTouchWhileItFadesGivesTheFullLightAndTheSameTimeAgain() {
    lamp.choose(15)
    pass(14 * minute + 40_000L)
    assertTrue(lamp.touched())
    assertEquals(.9f, level(), 0f)
    pass(15 * minute - 1)
    assertEquals(emptyList<String>(), effects)
    pass(minute)
    assertEquals(listOf("sleep"), effects)
  }

  @Test fun aTouchBeforeTheFadeChangesNothing() {
    lamp.choose(15)
    pass(10 * minute)
    assertFalse(lamp.touched())
    pass(5 * minute + 1_000L)
    assertEquals(listOf("sleep"), effects)
  }

  @Test fun aLampWokenAfterItWentOutLightsForTheSameTimeAgain() {
    lamp.choose(15)
    pass(16 * minute)
    now += 180 * minute
    lamp.shown()
    assertEquals(.9f, level(), 0f)
    pass(14 * minute)
    assertEquals(listOf("sleep"), effects)
    pass(2 * minute)
    assertEquals(listOf("sleep", "sleep"), effects)
  }

  @Test fun theSleepButtonEndsTheTimeUntilTheLampIsWoken() {
    lamp.slept()
    assertNull("Never stays never", lamp.step())
    assertEquals(.9f, level(), 0f)
    lamp.choose(15)
    lamp.slept()
    pass(60 * minute)
    assertEquals(emptyList<String>(), effects)
    lamp.shown()
    assertEquals(.9f, level(), 0f)
    pass(16 * minute)
    assertEquals(listOf("sleep"), effects)
  }

  @Test fun anOpenPercentSheetHasTimeToBeRead() {
    lamp.choose(15)
    pass(14 * minute + 30_000L)
    lamp.sheetChanged()
    assertEquals(.9f, level(), 0f)
    pass(3 * minute - 1)
    assertEquals(emptyList<String>(), effects)
    pass(minute)
    assertEquals(listOf("sleep"), effects)
  }

  @Test fun aSheetNeverShortensTheTime() {
    lamp.choose(60)
    lamp.sheetChanged()
    pass(59 * minute)
    assertEquals(emptyList<String>(), effects)
  }

  // ----- what comes first

  @Test fun nothingSleepsUnderSomethingThatComesFirst() {
    lamp.choose(15)
    pass(14 * minute + 30_000L)
    first = true
    pass(1_000L)
    assertEquals("its brightness isn't held down by the fade", .9f, level(), .02f)
    pass(120 * minute)
    assertEquals(emptyList<String>(), effects)
    first = false
    pass(50_000L)
    assertEquals("the fade is a whole minute again", emptyList<String>(), effects)
    pass(15_000L)
    assertEquals(listOf("sleep"), effects)
  }

  @Test fun aCardThatLightsTheScreenAfterTheLampWentOutGetsTheFullLight() {
    lamp.choose(15)
    pass(15 * minute)
    assertEquals(listOf("sleep"), effects)
    assertEquals(LampOffTimer.LOWEST, level(), 0f)
    first = true // Android hasn't paused the lamp yet, so no resume follows
    pass(1_000L)
    assertEquals(.9f, level(), .02f)
    assertEquals("the screen is kept on again, once", listOf("sleep", "lit"), effects)
    pass(9 * minute)
    assertEquals(.9f, level(), .02f)
    assertEquals(listOf("sleep", "lit"), effects)
  }

  @Test fun aCardThatComesAndGoesAfterSleepNeverStartsALoop() {
    lamp.choose(15)
    pass(15 * minute)
    first = true
    pass(1_000L)
    first = false
    pass(50_000L)
    assertEquals("a whole fade first", listOf("sleep", "lit"), effects)
    pass(120 * minute)
    assertEquals("out once more, and it stays out", listOf("sleep", "lit", "sleep"), effects)
    assertEquals(LampOffTimer.LOWEST, level(), 0f)
  }

  @Test fun aRingingTimerComesFirstWithoutItsCard() {
    val context = Mockito.mock(Context::class.java)
    fun comesFirst() = LampOffGuard.somethingFirst(context, card = { false })
    @Suppress("UNCHECKED_CAST")
    val timers = SharedTimers::class.java.getDeclaredField("mutable").apply { isAccessible = true }
        .get(null) as MutableStateFlow<List<SharedTimer>>
    val before = timers.value
    fun timer(state: SharedTimerState) = SharedTimer(id = "tea", name = "Tea", room = "Kitchen", origin = "here",
        durationMs = minute, endAtMs = 0L, remainingMs = 0L, state = state, seq = 1L, by = "here", changedAtMs = 1_000L)
    try {
      for (state in SharedTimerState.values()) {
        timers.value = listOf(timer(state))
        assertEquals("$state", state == SharedTimerState.RINGING, comesFirst())
      }
    } finally { timers.value = before }
  }

  @Test fun somethingThatStartsInTheLastMomentStillComesFirst() {
    lamp.choose(15)
    pass(15 * minute - 1)
    first = true
    now += 1
    lamp.step()
    assertEquals(emptyList<String>(), effects)
  }

  @Test fun aLampThatWasCoveredFadesBeforeItGoesOut() {
    lamp.choose(15)
    pass(5 * minute)
    lamp.covered()
    now += 20 * minute // an alarm's own screen; the lamp doesn't look meanwhile
    lamp.shown()
    assertEquals(.9f, level(), .001f)
    pass(minute - 1)
    assertEquals(emptyList<String>(), effects)
    pass(1_000L)
    assertEquals(listOf("sleep"), effects)
  }

  @Test fun theTimeGoesOnBehindAnotherScreen() {
    lamp.choose(30)
    pass(5 * minute)
    lamp.covered()
    now += 10 * minute
    lamp.shown()
    pass(15 * minute + 1_000L)
    assertEquals(listOf("sleep"), effects)
  }

  @Test fun alarmSunriseAlertRoutineAndCallComeFirst() {
    val context = Mockito.mock(Context::class.java)
    fun comesFirst() = LampOffGuard.somethingFirst(context, card = { false })
    assertFalse(comesFirst())
    AlarmRinging.started(0, "Alarm")
    assertTrue("alarm", comesFirst())
    AlarmRinging.dismissForTest()
    WakeLightState.started(20, chime = false)
    assertTrue("sunrise", comesFirst())
    WakeLightState.ended()
    withoutCards {
      CriticalTakeover.set(null, true)
      assertTrue("alert", comesFirst())
      CriticalTakeover.set(null, false)
    }
    RoutineScreenState.running = true
    assertTrue("routine", comesFirst())
    RoutineScreenState.running = false
    CallInProgress.follow(CallMachine.reduce(CallState(),
        CallEvent.Dial("call", CallContact("kitchen", "Kitchen"), CallKind.CALL, video = true, now = 1_000L)).state)
    assertTrue("room call", comesFirst())
    CallInProgress.follow(CallState())
    assertFalse(comesFirst())
    assertTrue("a card over the lamp", LampOffGuard.somethingFirst(context, card = { true }))
  }

  @Test fun anotherAppsCallComesFirst() {
    val context = Mockito.mock(Context::class.java)
    val audio = Mockito.mock(AudioManager::class.java)
    `when`(context.getSystemService(AudioManager::class.java)).thenReturn(audio)
    for (mode in listOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
      `when`(audio.mode).thenReturn(mode)
      assertTrue("mode $mode", LampOffGuard.somethingFirst(context, card = { false }))
    }
    `when`(audio.mode).thenReturn(AudioManager.MODE_NORMAL)
    assertFalse(LampOffGuard.somethingFirst(context, card = { false }))
  }

  @Test fun onlyMetasOwnHomeCountsAsACallAndNotForEver() {
    val context = Mockito.mock(Context::class.java)
    fun comesFirst() = LampOffGuard.somethingFirst(context, card = { false })
    val before = Triple(DreamPolicy.bridgeAt, DreamPolicy.inStockHandoff, DreamPolicy.portalHomeHandoff)
    try {
      DreamPolicy.bridgeAt = System.currentTimeMillis() - minute
      DreamPolicy.inStockHandoff = true
      DreamPolicy.portalHomeHandoff = false
      assertFalse("a spoken request left it behind", comesFirst())
      DreamPolicy.portalHomeHandoff = true
      assertTrue(comesFirst())
      DreamPolicy.bridgeAt = System.currentTimeMillis() - DreamPolicy.BRIDGE_STALE_MS - minute
      assertFalse("left over from last evening", comesFirst())
    } finally {
      DreamPolicy.bridgeAt = before.first
      DreamPolicy.inStockHandoff = before.second
      DreamPolicy.portalHomeHandoff = before.third
    }
  }

  // ----- a rebuilt screen, and the switch

  @Test fun aRebuiltScreenKeepsItsTime() {
    val timer = LampOffTimer().chosen(30, now)
    assertEquals(timer, LampOffTimer().restored(30, timer.endMs, over = false, now = now + 10 * minute))
    val slept = timer.slept()
    assertEquals(slept, LampOffTimer().restored(30, timer.endMs, over = true, now = now + 90 * minute))
  }

  @Test fun aSavedTimeThatCannotBeRightIsNotKept() {
    assertEquals(LampOffTimer(), LampOffTimer().restored(7, now + minute, over = false, now = now))
    assertEquals(LampOffTimer(), LampOffTimer().restored(LampOffTimer.NEVER, now + minute, over = false, now = now))
    // The clock it counts on starts again at a reboot.
    assertEquals(LampOffTimer().chosen(15, now), LampOffTimer().restored(15, now + 16 * minute, over = false, now = now))
  }

  @Test fun theSwitchIsOffAtFirstAndApartFromTheLight() {
    val portal = PrefsPortal()
    assertFalse(LampOffConfig.load(portal.context).enabled)
    LampOffConfig.setEnabled(portal.context, true)
    assertTrue(LampOffConfig.load(portal.context).enabled)
    LampStore.save(portal.context, ApprovedLampState(.3f, .1f, true))
    assertTrue(LampOffConfig.load(portal.context).enabled)
    LampOffConfig.setEnabled(portal.context, false)
    assertFalse(LampOffConfig.load(portal.context).enabled)
    assertEquals(ApprovedLampState(.3f, .1f, true), LampStore.load(portal.context))
  }

  @Test fun aMinuteIsAMinuteUnlessATestSaysOtherwise() {
    val portal = PrefsPortal()
    assertEquals(minute, LampOffConfig.minuteMs(portal.context))
    portal.prefs(LampStore.PREFS).edit().putInt("off_test_minute_ms", 2_000).apply()
    assertEquals(2_000L, LampOffConfig.minuteMs(portal.context))
  }
}
