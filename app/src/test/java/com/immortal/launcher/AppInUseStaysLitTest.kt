/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import org.json.JSONObject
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

/** The photo frame's idle countdown ends with the frame, and the screensaver comes back once the screen is lit again. */
class AppInUseStaysLitTest {
  private val device = AlarmTestDevice()
  private val markers = Triple(DreamPolicy.userExitAt, DreamPolicy.bridgeAt, DreamPolicy.inStockHandoff)

  @Before fun quiet() {
    DreamPolicy.userExitAt = 0L; DreamPolicy.bridgeAt = 0L; DreamPolicy.inStockHandoff = false
    CallInProgress.follow(CallState())
  }

  @After fun restore() {
    DreamPolicy.userExitAt = markers.first; DreamPolicy.bridgeAt = markers.second; DreamPolicy.inStockHandoff = markers.third
  }

  private fun AlarmTestDevice.idle() = armed.values.singleOrNull { it.action == SleepScheduler.ACTION_IDLE }

  /** A Portal whose photo frame has been counting towards the idle screen-off. */
  private fun counting(block: AlarmTestDevice.() -> Unit) = device.use {
    put("immortal_screensaver", "enabled" to true, "idle_sleep_min" to 30, "overnight_enabled" to false)
    SleepScheduler.onReturnedToLauncher(context)
    SleepScheduler.onScreensaverStarted(context)
    assertNotNull(idle())
    effects.clear()
    try { block() } finally { SleepScheduler.onReturnedToLauncher(context) }
  }

  /** The frame's own context is the Portal's, as it is on a device. */
  private fun AlarmTestDevice.ownedDream(): PhotoDreamService {
    val alarms = context.getSystemService(AlarmManager::class.java)
    return Mockito.mock(PhotoDreamService::class.java).also {
      `when`(it.getSystemService(AlarmManager::class.java)).thenReturn(alarms)
    }
  }

  @Test fun navigationAwayFromTheFrameEndsItsCount() = counting {
    val dream = ownedDream()
    ImmortalDreamNavigation.attached(dream)
    try {
      assertTrue(ImmortalDreamNavigation.dismissForNavigation())
      assertNull(idle())
    } finally { ImmortalDreamNavigation.detached(dream) }
  }

  @Test fun navigationWithoutAFrameLeavesTheCountAlone() = counting {
    assertFalse(ImmortalDreamNavigation.dismissForNavigation())
    assertNotNull(idle())
  }

  @Test fun anAppOpenedOverHomesOwnPhotosEndsTheirCount() = counting {
    val packages = Mockito.mock(PackageManager::class.java)
    `when`(context.packageManager).thenReturn(packages)
    `when`(packages.getLaunchIntentForPackage("com.example.music")).thenReturn(Mockito.mock(Intent::class.java, Mockito.RETURNS_SELF))
    assertTrue(RemoteApps.launch(context, "com.example.music"))
    assertEquals(listOf("activity"), effects)
    assertNull(idle())
  }

  @Test fun aTapOnANotificationEndsTheCount() = counting {
    val packages = Mockito.mock(PackageManager::class.java)
    `when`(context.packageManager).thenReturn(packages)
    `when`(packages.getLaunchIntentForPackage("com.example.music")).thenReturn(Mockito.mock(Intent::class.java, Mockito.RETURNS_SELF))
    assertTrue(NotifyTarget.open(context, "com.example.music"))
    assertNull(idle())
  }

  @Test fun aDreamTheUserLeftEndsTheCount() = counting {
    DreamPolicy.userExitAt = System.currentTimeMillis()
    DreamPolicy.onImmortalDreamingStopped(context)
    assertNull(idle())
    assertTrue("$effects", effects.isEmpty())
  }

  @Test fun aDreamThatEndedInSleepEndsTheCount() = counting {
    interactive = false
    DreamPolicy.onImmortalDreamingStopped(context)
    assertNull(idle())
  }

  /** The handoff may be hours old ("Hey Jarvis" over Spotify): the screen must still go off by itself. */
  @Test fun aSuppressedStopKeepsTheCountAndTheScreenStillGoesOff() = counting {
    DreamPolicy.inStockHandoff = true
    val due = idle()?.atMs
    DreamPolicy.onImmortalDreamingStopped(context)
    assertEquals(due, idle()?.atMs)
    assertTrue("the frame stays away: $effects", effects.isEmpty())
    SleepScheduler.onIdleElapsed(context)
    assertEquals(listOf("lock"), effects)
  }

  @Test fun anAppOpenedUnderThePinnedCurtainEndsItsCount() = counting {
    val portal = context
    val curtain = object : PinnedScreensaverHost {
      override var pinned = true
      override var covered = true
      override val context: Context get() = portal
      override fun pinCurrent() = false
      override fun release() { pinned = false; covered = false }
      override fun showFrame() = false
      override fun windowsChanged() = Unit
      override fun nativeDreamAttached() = Unit
      override fun nativeDreamDetached() = Unit
      override fun status(): JSONObject = JSONObject()
    }
    PinnedAppScreensaver.attach(curtain)
    try {
      assertTrue(ImmortalDreamNavigation.dismissForNavigation())
      assertNull(idle())
    } finally {
      PinnedAppScreensaver.detach(curtain)
      PinnedAppScreensaver.release()
    }
  }

  @Test fun aDreamThatComesStraightBackKeepsCounting() = counting {
    val due = idle()?.atMs
    elapsedMs += 60_000L
    DreamPolicy.onImmortalDreamingStopped(context)
    assertEquals("the frame is relaunched", listOf("activity"), effects)
    assertEquals(due, idle()?.atMs)
  }

  @Test fun aCountThatWaitsForACallSurvivesTheFrameItReplaced() = counting {
    SleepScheduler.onCallShown(context)
    val dream = ownedDream()
    ImmortalDreamNavigation.attached(dream)
    try { ImmortalDreamNavigation.dismissForNavigation() } finally { ImmortalDreamNavigation.detached(dream) }
    DreamPolicy.onImmortalDreamingStopped(context)
    assertNotNull("a stuck call must still end in a dark screen", idle())
  }

  // ----- the screensaver, switched off by the idle screen-off

  @Test fun theScreensaverIsBackOnceTheScreenLightsOverAnApp() = counting {
    SleepScheduler.onIdleElapsed(context)
    assertEquals(listOf("lock"), effects)
    interactive = false
    SleepScheduler.onScreenOn(context)
    assertNull("still dark", secureInts["screensaver_enabled"])
    interactive = true
    SleepScheduler.onScreenOn(context)
    assertEquals(1, secureInts["screensaver_enabled"])
  }

  @Test fun aScreensaverTheUserTurnedOffStaysOff() = counting {
    put("immortal_screensaver", "enabled" to false)
    SleepScheduler.onScreenOn(context)
    assertNull(secureInts["screensaver_enabled"])
  }
}
