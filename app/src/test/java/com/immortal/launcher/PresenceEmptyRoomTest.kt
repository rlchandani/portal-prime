/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** The camera service said nobody is there; Android ending the screensaver is no reason to say otherwise. */
class PresenceEmptyRoomTest {
  private val nobody = PresenceState(Presence.ABSENT, ScreenState.DREAMING, confident = true, sinceMs = 1L, source = PresenceSource.PORTAL)

  private var clockMs = 1_000_000L
  /** The checks waiting on the main thread, with the time each is due. */
  private val waiting = mutableMapOf<Runnable, Long>()
  private var checks = 0

  private fun pass(minutes: Int) {
    val end = clockMs + minutes * 60_000L
    while (true) {
      val (check, due) = waiting.entries.filter { it.value <= end }.minByOrNull { it.value }?.toPair() ?: break
      waiting -= check
      clockMs = due
      checks++
      check.run()
    }
    clockMs = end
  }

  /** Another test may have left the camera seeing somebody. */
  @Before fun theCameraIsQuiet() = PresenceHub.onMetaQuiet()

  /** As it was that night. */
  private var lit = true
  private val entity = MqttPresence()
  /** All that Home Assistant's entity was told, change by change. */
  private val told = mutableListOf<String>()
  private val connection = PresenceHub.Listener { told += entity.payload(it) { lit } }

  /** What it shows; asked anew, as at each heartbeat. */
  private fun homeAssistant(): String = entity.payload(PresenceHub.current) { lit }

  /** An always-on Portal whose photo frame is running, with nothing known yet. */
  private fun onAPinnedFrame(action: (Context) -> Unit) {
    val context = ScreensaverTestPrefs(
        mapOf("enabled" to true, "presence_mode" to FrameMode.ALWAYS_ON.name, "battery_saver" to false,
            "overnight_enabled" to false)).context
    val power = Mockito.mock(PowerManager::class.java)
    `when`(power.isInteractive).thenAnswer { lit }
    `when`(context.getSystemService(PowerManager::class.java)).thenReturn(power)
    `when`(context.applicationContext).thenReturn(context)
    val current = PresenceHub::class.java.getDeclaredField("current").apply { isAccessible = true }
    val before = PresenceHub.current
    val hold = PresenceHub.touchHold
    val over = TouchHold::class.java.getDeclaredField("expired").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST") val expired = over.get(hold) as () -> Unit
    PresenceHub.touchHold = TouchHold({ clockMs }, { check, delayMs -> waiting[check] = clockMs + delayMs }, { waiting -= it }, expired)
    val policy = Triple(DreamPolicy.userExitAt, DreamPolicy.bridgeAt, DreamPolicy.inStockHandoff)
    try {
      current.set(PresenceHub, PresenceState(Presence.UNKNOWN, ScreenState.OFF, confident = false, sinceMs = 0L))
      DreamPolicy.userExitAt = 0L
      DreamPolicy.bridgeAt = 0L
      DreamPolicy.inStockHandoff = false
      PresenceHub.addListener(connection)
      Mockito.mockStatic(Log::class.java).use { action(context) }
      assertEquals("never a third answer", emptySet<String>(), told.toSet() - setOf("ON", "OFF"))
    } finally {
      PresenceHub.removeListener(connection)
      // Forgets the camera's last word for the tests after this one; Log is no longer there for the change itself.
      runCatching { PresenceHub.onMetaPresence(context, present = true) }
      PresenceHub.onMetaQuiet()
      PresenceHub.touchHold = hold
      current.set(PresenceHub, before)
      DreamPolicy.userExitAt = policy.first
      DreamPolicy.bridgeAt = policy.second
      DreamPolicy.inStockHandoff = policy.third
    }
  }

  /** The night in the log: 01:11:56 "nobody", 01:31:09 Android ends the screensaver, and it stayed "somebody" from then on. */
  @Test fun theLoggedNightIsNeverCalledOccupied() = onAPinnedFrame { context ->
    PresenceHub.onDreamStarted(context)
    assertEquals("the evening before", "ON", homeAssistant())
    PresenceHub.onMetaPresence(context, present = false)
    assertEquals("a sure nobody", "OFF", homeAssistant())

    DreamPolicy.onDreamingStopped(context)
    assertEquals(Presence.ABSENT, PresenceHub.current.presence)
    assertFalse("not sure any more", PresenceHub.current.confident)
    assertEquals("still empty there", "OFF", homeAssistant())
    assertEquals("portal", mqttPresenceSource(PresenceHub.current))
    assertFalse("the photo frame opens again as before", IdleFramePolicy.roomEmpty(PresenceHub.current))

    // The frame that opens again reports a start too.
    PresenceHub.onDreamStarted(context)
    assertEquals("OFF", homeAssistant())
    DreamPolicy.onDreamingStopped(context)
    assertEquals("OFF", homeAssistant())
    assertEquals("one change that night", setOf("OFF"), told.dropWhile { it == "ON" }.toSet())
  }

  @Test fun theServiceOrATapSaysSomebodyIsBack() = onAPinnedFrame { context ->
    PresenceHub.onMetaPresence(context, present = false)
    DreamPolicy.onDreamingStopped(context)
    PresenceHub.onMetaPresence(context, present = true)
    assertEquals("the service", "ON", homeAssistant())

    PresenceHub.onMetaPresence(context, present = false)
    DreamPolicy.onDreamingStopped(context)
    PresenceHub.onInteraction(context)
    assertEquals("an unlock", "ON", homeAssistant())
    DreamPolicy.onDreamingStopped(context)
    assertEquals("the old \"nobody\" doesn't come back", "ON", homeAssistant())

    PresenceHub.onMetaPresence(context, present = false)
    DreamPolicy.userExitAt = System.currentTimeMillis()
    DreamPolicy.onDreamingStopped(context)
    assertEquals("a tap on the frame", "ON", homeAssistant())
  }

  /** Home and the photo frame send their touches to [SleepScheduler.onInteraction]. */
  @Test fun aTouchOnHomeCorrectsAWrongNobody() = onAPinnedFrame { context ->
    Mockito.mockStatic(SystemClock::class.java).use {
      for (sure in listOf(true, false)) {
        PresenceHub.onMetaPresence(context, present = false)
        if (!sure) DreamPolicy.onDreamingStopped(context)
        PresenceHub.onAppFocused(context) // Home is in front
        assertEquals("sure $sure", "OFF", homeAssistant())
        SleepScheduler.onInteraction(context)
        assertEquals("sure $sure", "ON", homeAssistant())
        assertEquals(PresenceSource.PROXY, PresenceHub.current.source)
        assertEquals("the screen is left alone", ScreenState.INTERACTIVE, PresenceHub.current.screen)
      }
    }
  }

  @Test fun withoutACameraReportATouchStartsNothing() = onAPinnedFrame { context ->
    PresenceHub.onTouched(context)
    PresenceHub.onInteraction(context)
    assertTrue(waiting.isEmpty())
  }

  @Test fun aTouchHoldsForFifteenMinutesAfterTheLastOne() = onAPinnedFrame { context ->
    PresenceHub.onMetaPresence(context, present = false)
    PresenceHub.onTouched(context)
    pass(minutes = 14)
    PresenceHub.onTouched(context)
    pass(minutes = 14)
    assertEquals("counted from the last touch", "ON", homeAssistant())
    PresenceHub.onAppFocused(context)
    pass(minutes = 1)
    assertEquals("nobody again for the launcher", Presence.ABSENT, PresenceHub.current.presence)
    assertFalse("but not sure, and somebody may sit there", PresenceHub.current.confident)
    assertEquals("ON", homeAssistant())
    assertEquals("portal", mqttPresenceSource(PresenceHub.current))
    PresenceHub.onTouched(context)
    assertEquals("ON", homeAssistant())
  }

  @Test fun aTapThatClosesTheFrameHoldsAsLong() = onAPinnedFrame { context ->
    val taps = listOf<() -> Unit>({ PresenceHub.onInteraction(context) },
        { DreamPolicy.userExitAt = System.currentTimeMillis(); DreamPolicy.onDreamingStopped(context) })
    for (tap in taps) {
      PresenceHub.onMetaPresence(context, present = false)
      tap()
      pass(minutes = 14)
      assertEquals("ON", homeAssistant())
      pass(minutes = 1)
      assertEquals("unsure is no reason for lights off", "ON", homeAssistant())
      PresenceHub.onMetaPresence(context, present = false)
      assertEquals("a sure one is", "OFF", homeAssistant())
    }
  }

  @Test fun anyCameraReportEndsTheHold() = onAPinnedFrame { context ->
    for (present in listOf(true, false)) {
      PresenceHub.onMetaPresence(context, present = false)
      PresenceHub.onTouched(context)
      PresenceHub.onMetaPresence(context, present)
      assertTrue("nothing is left waiting", waiting.isEmpty())
      pass(minutes = 60)
      assertEquals(if (present) "ON" else "OFF", homeAssistant())
    }
  }

  @Test fun aDarkScreenLeavesOneCheckAndNoMore() = onAPinnedFrame { context ->
    PresenceHub.onMetaPresence(context, present = false)
    repeat(20) { PresenceHub.onTouched(context) }
    assertEquals(1, waiting.size)
    DreamPolicy.userExitAt = 0L
    lit = false
    PresenceHub.onDreamStopped(context, DreamStopVerdict.SLEEP)
    pass(minutes = 8 * 60)
    assertEquals(1, checks)
    assertTrue(waiting.isEmpty())
    assertEquals("OFF", homeAssistant())
    lit = true
    assertEquals("lit again by something else: not somebody", "OFF",
        entity.payload(presenceAfterScreenOn(PresenceHub.current, confident = false)) { lit })
  }

  /** Somebody the camera missed touches the screen, it goes dark, and much later it lights up again. */
  @Test fun litAgainAfterADarkScreenItTakesATouchToSayOn() = onAPinnedFrame { context ->
    PresenceHub.onMetaPresence(context, present = false)
    PresenceHub.onTouched(context)
    assertEquals("ON", homeAssistant())
    lit = false
    PresenceHub.onDreamStopped(context, DreamStopVerdict.SLEEP)
    pass(minutes = 15)
    assertEquals("OFF", homeAssistant())
    lit = true
    PresenceHub.onAppFocused(context)
    assertEquals("light alone is no sign of anybody", "OFF", homeAssistant())
    PresenceHub.onTouched(context)
    assertEquals("the first touch is", "ON", homeAssistant())
    pass(minutes = 14)
    assertEquals("ON", homeAssistant())
  }

  /** "Lights off after 15 minutes empty" at bedtime: the screen going dark must not restart that. */
  @Test fun aSureNobodyStaysOffWhenTheScreenGoesDark() {
    assertEquals("OFF", entity.payload(nobody) { true })
    val dark = presenceAfterGuess(nobody, Presence.UNKNOWN, ScreenState.OFF, confident = false)
    assertEquals("OFF", entity.payload(dark) { false })
    assertEquals("lit again without a sign of anybody", "OFF",
        entity.payload(presenceAfterScreenOn(dark, confident = false)) { true })
  }

  @Test fun aTouchChangesNothingElse() {
    for (presence in Presence.entries) for (source in PresenceSource.entries) {
      val before = nobody.copy(presence = presence, source = source)
      val after = presenceAfterTouch(before, confident = false)
      if (presence == Presence.PRESENT) assertEquals(before, after)
      else assertEquals(before.copy(presence = Presence.PRESENT, confident = false, source = PresenceSource.PROXY), after)
    }
  }

  @Test fun withoutTheCameraServiceNothingChanges() = onAPinnedFrame { context ->
    DreamPolicy.onDreamingStopped(context)
    assertEquals(Presence.PRESENT, PresenceHub.current.presence)
    assertEquals(PresenceSource.PROXY, PresenceHub.current.source)
    val slept = nobody.copy(source = PresenceSource.PROXY)
    assertEquals(Presence.PRESENT, presenceAfterGuess(slept, Presence.PRESENT, ScreenState.DREAMING, confident = false).presence)
    assertEquals(Presence.PRESENT, presenceAfterDreamStarted(slept, confident = false).presence)
    assertEquals(Presence.UNKNOWN, presenceAfterScreenOn(slept, confident = false).presence)
  }

  /** An always-on screen that goes dark says nothing about who is in the room; the camera does. */
  @Test fun somebodyTheCameraSeesKeepsTheLightsOnInTheDark() = onAPinnedFrame { context ->
    PresenceHub.onMetaPresence(context, present = true)
    lit = false
    PresenceHub.onDreamStopped(context, DreamStopVerdict.SLEEP)
    assertFalse(PresenceHub.current.confident)
    assertEquals("ON", homeAssistant())
    PresenceHub.onMetaQuiet()
    assertEquals("the camera says nothing any more: the dark screen counts as before", "OFF", homeAssistant())

    PresenceHub.onMetaPresence(context, present = true)
    PresenceHub.onDreamStopped(context, DreamStopVerdict.SLEEP)
    PresenceHub.onMetaPresence(context, present = false)
    assertEquals("a sure nobody", "OFF", homeAssistant())
  }

  /** Home Assistant takes "unknown" with the screen on for "somebody". */
  @Test fun theScreenGoingOffAndOnKeepsTheRoomEmpty() {
    val off = presenceAfterGuess(nobody, Presence.UNKNOWN, ScreenState.OFF, confident = false)
    assertEquals(nobody.copy(screen = ScreenState.OFF, confident = false), off)
    assertEquals(nobody.copy(screen = ScreenState.INTERACTIVE, confident = false), presenceAfterScreenOn(off, confident = false))
    assertEquals(nobody.copy(confident = false), presenceAfterConfidence(nobody, confident = false))
    assertEquals(Presence.UNKNOWN,
        presenceAfterConfidence(nobody.copy(presence = Presence.PRESENT), confident = false).presence)
  }

  /** Where the screen follows presence, Android starts the screensaver because it saw somebody. */
  @Test fun aStartThatCanBeTrustedCountsAsBefore() {
    assertEquals(PresenceState(Presence.PRESENT, ScreenState.DREAMING, confident = true, sinceMs = 1L),
        presenceAfterDreamStarted(nobody.copy(screen = ScreenState.OFF), confident = true))
  }

  /** A hint that somebody is there takes the certainty away, and only better evidence brings it back. */
  @Test fun aForcedEndMakesNobodyUnsure() {
    val unsure = presenceAfterGuess(nobody, Presence.PRESENT, ScreenState.DREAMING, confident = true)
    assertEquals(nobody.copy(confident = false), unsure)
    assertFalse("power plugged in", presenceAfterConfidence(unsure, confident = true).confident)
    assertFalse("the screen came on", presenceAfterScreenOn(unsure, confident = true).confident)
    assertTrue("the screen went dark by itself", presenceAfterGuess(unsure, Presence.ABSENT, ScreenState.OFF, confident = true).confident)
  }

  @Test fun homeAssistantAsksTheScreenOnlyWhenNothingIsKnown() {
    fun payload(presence: Presence, confident: Boolean, screenOn: Boolean) =
        MqttPresence { false }.payload(nobody.copy(presence = presence, confident = confident)) { screenOn }
    assertEquals("ON", payload(Presence.UNKNOWN, confident = false, screenOn = true))
    assertEquals("OFF", payload(Presence.UNKNOWN, confident = false, screenOn = false))
    assertEquals("ON", payload(Presence.PRESENT, confident = false, screenOn = false))
    assertEquals("OFF", payload(Presence.ABSENT, confident = true, screenOn = true))
    assertEquals("nothing said before", "ON", payload(Presence.ABSENT, confident = false, screenOn = true))
  }
}
