/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** H1: the photo frame never covers (and the dark window never blanks) a ringing alarm or the sunrise light. */
class AlarmOwnsScreenTest {
  private val effects = mutableListOf<String>()

  @Before fun quiet() = clear()
  @After fun clear() {
    AlarmRinging.dismissForTest()
    WakeLightState.ended()
    RoutineScreenState.running = false
  }

  @Test fun theFrameComesBackWhenNothingIsRinging() {
    dreamStops()
    assertEquals(listOf("activity"), effects)
  }

  @Test fun aRingingAlarmIsNotCoveredWhenTheDreamStops() {
    AlarmRinging.started(0, "Alarm")
    dreamStops()
    assertEquals(emptyList<String>(), effects)
  }

  @Test fun aRingingAlarmInsideTheDarkWindowIsNeitherCoveredNorBlanked() {
    AlarmRinging.started(0, "Alarm")
    dreamStops("overnight_enabled" to true, "overnight_start_min" to minute(-60), "overnight_end_min" to minute(60))
    assertEquals(emptyList<String>(), effects)
  }

  @Test fun theSunriseLightIsNotCovered() {
    WakeLightState.started(20, chime = true)
    dreamStops()
    assertEquals(emptyList<String>(), effects)
  }

  @Test fun routinesKeepTheirOwnership() {
    RoutineScreenState.running = true
    dreamStops()
    assertEquals(emptyList<String>(), effects)
  }

  @Test fun aRemoteScreensaverCommandCannotCoverTheAlarm() {
    AlarmRinging.started(0, "Alarm")
    var launched = false
    val looper = Mockito.mockStatic(android.os.Looper::class.java)
    looper.use {
      val result = PinnedAppScreensaver.selectFrame { launched = true; true }
      assertFalse(result.getBoolean("ok"))
      assertEquals("alarm_on_screen", result.getString("result"))
    }
    assertFalse(launched)
  }

  @Test fun theOwnersAreRankedWithTheAlarmFirst() {
    assertNull(ScreenOwner.current())
    RoutineScreenState.running = true
    assertEquals(ScreenOwner.Owner.ROUTINE, ScreenOwner.current())
    assertNull("a routine is not a wake-up", ScreenOwner.waking())
    WakeLightState.started(20, chime = false)
    assertEquals(ScreenOwner.Owner.WAKE_LIGHT, ScreenOwner.current())
    AlarmRinging.started(0, "Alarm")
    assertEquals(ScreenOwner.Owner.ALARM, ScreenOwner.current())
  }

  @Test fun aLightThatNeverClosedLetsGoByItself() {
    val light = WakeLightState.started(20, chime = false, now = 1_000L)
    val end = 1_000L + (20 + WakeLightState.HOLD_MINUTES) * 60_000L
    assertNotNull(WakeLightState.active(light, end - 1))
    assertNull(WakeLightState.active(light, end))
  }

  private fun minute(delta: Int): Int = Calendar.getInstance().let {
    Math.floorMod(it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) + delta, 24 * 60)
  }

  private fun dreamStops(vararg saved: Pair<String, Any?>) {
    val context: Context = ScreensaverTestPrefs(mapOf<String, Any?>("enabled" to true) + saved).context
    val power = Mockito.mock(PowerManager::class.java)
    `when`(power.isInteractive).thenReturn(true)
    `when`(context.getSystemService(PowerManager::class.java)).thenReturn(power)
    `when`(context.applicationContext).thenReturn(context)
    `when`(context.contentResolver).thenReturn(Mockito.mock(ContentResolver::class.java))
    val admin = Mockito.mock(DevicePolicyManager::class.java)
    `when`(context.getSystemService(DevicePolicyManager::class.java)).thenReturn(admin)
    `when`(admin.isAdminActive(Mockito.any(ComponentName::class.java))).thenReturn(true)
    Mockito.doAnswer { effects += "lock"; null }.`when`(admin).lockNow()
    Mockito.doAnswer { effects += "activity"; null }.`when`(context).startActivity(Mockito.any(Intent::class.java))
    val previous = Triple(DreamPolicy.userExitAt, DreamPolicy.bridgeAt, DreamPolicy.inStockHandoff)
    PinnedAppScreensaver.release()
    try {
      DreamPolicy.userExitAt = 0L; DreamPolicy.bridgeAt = 0L; DreamPolicy.inStockHandoff = false
      Mockito.mockStatic(Log::class.java).use {
        Mockito.mockStatic(Settings.Secure::class.java).use {
          Mockito.mockConstruction(ComponentName::class.java).use {
            Mockito.mockConstruction(Intent::class.java, Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)).use {
              DreamPolicy.onImmortalDreamingStopped(context)
            }
          }
        }
      }
    } finally {
      DreamPolicy.userExitAt = previous.first; DreamPolicy.bridgeAt = previous.second
      DreamPolicy.inStockHandoff = previous.third
    }
  }
}
