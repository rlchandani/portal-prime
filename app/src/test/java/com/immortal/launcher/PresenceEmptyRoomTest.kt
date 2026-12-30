/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.PowerManager
import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** The camera service said nobody is there; Android ending the screensaver is no reason to say otherwise. */
class PresenceEmptyRoomTest {
  private val nobody = PresenceState(Presence.ABSENT, ScreenState.DREAMING, confident = true, sinceMs = 1L, source = PresenceSource.PORTAL)

  /** What Home Assistant's entity shows; the screen is lit, as it was that night. */
  private fun homeAssistant() = mqttPresenceOn(PresenceHub.current.presence) { true }

  /** An always-on Portal whose photo frame is running, with nothing known yet. */
  private fun onAPinnedFrame(action: (Context) -> Unit) {
    val context = ScreensaverTestPrefs(
        mapOf("enabled" to true, "presence_mode" to FrameMode.ALWAYS_ON.name, "battery_saver" to false)).context
    val power = Mockito.mock(PowerManager::class.java)
    `when`(power.isInteractive).thenReturn(true)
    `when`(context.getSystemService(PowerManager::class.java)).thenReturn(power)
    `when`(context.applicationContext).thenReturn(context)
    val current = PresenceHub::class.java.getDeclaredField("current").apply { isAccessible = true }
    val before = PresenceHub.current
    val policy = Triple(DreamPolicy.userExitAt, DreamPolicy.bridgeAt, DreamPolicy.inStockHandoff)
    try {
      current.set(PresenceHub, PresenceState(Presence.UNKNOWN, ScreenState.OFF, confident = false, sinceMs = 0L))
      DreamPolicy.userExitAt = 0L
      DreamPolicy.bridgeAt = 0L
      DreamPolicy.inStockHandoff = false
      Mockito.mockStatic(Log::class.java).use { action(context) }
    } finally {
      current.set(PresenceHub, before)
      DreamPolicy.userExitAt = policy.first
      DreamPolicy.bridgeAt = policy.second
      DreamPolicy.inStockHandoff = policy.third
    }
  }

  /** The night in the log: 01:11:56 "nobody", 01:31:09 Android ends the screensaver, and it stayed "somebody" from then on. */
  @Test fun theLoggedNightStaysEmpty() = onAPinnedFrame { context ->
    PresenceHub.onDreamStarted(context)
    assertTrue("the evening before", homeAssistant())
    PresenceHub.onMetaPresence(context, present = false)
    assertEquals(Presence.ABSENT, PresenceHub.current.presence)
    assertFalse(homeAssistant())

    DreamPolicy.onDreamingStopped(context)
    assertEquals(Presence.ABSENT, PresenceHub.current.presence)
    assertFalse("not sure any more", PresenceHub.current.confident)
    assertFalse(homeAssistant())
    assertEquals("portal", mqttPresenceSource(PresenceHub.current))
    assertFalse("the photo frame opens again as before", IdleFramePolicy.roomEmpty(PresenceHub.current))

    // The frame that opens again reports a start too.
    PresenceHub.onDreamStarted(context)
    assertFalse(homeAssistant())
    DreamPolicy.onDreamingStopped(context)
    assertFalse(homeAssistant())
  }

  @Test fun theServiceOrATouchSaysSomebodyIsBack() = onAPinnedFrame { context ->
    PresenceHub.onMetaPresence(context, present = false)
    DreamPolicy.onDreamingStopped(context)
    PresenceHub.onMetaPresence(context, present = true)
    assertTrue("the service", homeAssistant())

    PresenceHub.onMetaPresence(context, present = false)
    DreamPolicy.onDreamingStopped(context)
    PresenceHub.onInteraction(context)
    assertTrue("a touch", homeAssistant())
    DreamPolicy.onDreamingStopped(context)
    assertTrue("the old \"nobody\" doesn't come back", homeAssistant())

    PresenceHub.onMetaPresence(context, present = false)
    DreamPolicy.userExitAt = System.currentTimeMillis()
    DreamPolicy.onDreamingStopped(context)
    assertTrue("a tap on the frame", homeAssistant())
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
    assertEquals("a forced end proves nobody", Presence.ABSENT,
        presenceAfterGuess(nobody, Presence.PRESENT, ScreenState.DREAMING, confident = true).presence)
  }

  @Test fun homeAssistantAsksTheScreenOnlyWhenNothingIsKnown() {
    assertTrue(mqttPresenceOn(Presence.UNKNOWN) { true })
    assertFalse(mqttPresenceOn(Presence.UNKNOWN) { false })
    assertTrue(mqttPresenceOn(Presence.PRESENT) { false })
    assertFalse(mqttPresenceOn(Presence.ABSENT) { true })
  }
}
