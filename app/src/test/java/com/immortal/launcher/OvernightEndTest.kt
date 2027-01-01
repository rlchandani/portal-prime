/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.stubbing.Answer

/** The dark overnight window hands an Always-on Portal its frame back, and leaves every other case dark. */
class OvernightEndTest {
  private val darkAlwaysOn = OvernightEnd.Facts(
      screensaverEnabled = true, overnightEnabled = true, inWindow = false, nightClock = false,
      frameHoldsScreen = true, screenInteractive = false, screenOwnedElsewhere = false)

  @Test fun anAlwaysOnPanelWakesWhenTheDarkWindowEnds() = assertTrue(OvernightEnd.wakesPanel(darkAlwaysOn))

  @Test fun aFrameThatFollowsPresenceStaysDark() =
      assertFalse(OvernightEnd.wakesPanel(darkAlwaysOn.copy(frameHoldsScreen = false)))

  @Test fun aWindowTurnedOffMeanwhileDoesNothing() =
      assertFalse(OvernightEnd.wakesPanel(darkAlwaysOn.copy(overnightEnabled = false)))

  @Test fun aWindowMovedMeanwhileStaysDarkUntilItsNewEnd() =
      assertFalse(OvernightEnd.wakesPanel(darkAlwaysOn.copy(inWindow = true)))

  @Test fun theNightClockEndsItself() = assertFalse(OvernightEnd.wakesPanel(darkAlwaysOn.copy(nightClock = true)))

  @Test fun noScreensaverMeansNoFrameToBringBack() =
      assertFalse(OvernightEnd.wakesPanel(darkAlwaysOn.copy(screensaverEnabled = false)))

  @Test fun aScreenInUseIsLeftAlone() =
      assertFalse(OvernightEnd.wakesPanel(darkAlwaysOn.copy(screenInteractive = true)))

  @Test fun aCallOrRoutineKeepsTheScreen() =
      assertFalse(OvernightEnd.wakesPanel(darkAlwaysOn.copy(screenOwnedElsewhere = true)))

  // The delivered alarm, through the real receiver, scheduler and saved settings.

  @Test fun theEndAlarmLightsAnAlwaysOnPanelAndOpensTheFrame() {
    assertEquals(listOf("wake", "activity"), deliverEnd())
  }

  @Test fun theEndAlarmLeavesAPresencePanelDark() {
    assertEquals(emptyList<String>(), deliverEnd("presence_mode" to FrameMode.PRESENCE.name))
  }

  @Test fun aLateEndAlarmAfterTheWindowWasTurnedOffStaysDark() {
    assertEquals(emptyList<String>(), deliverEnd("overnight_enabled" to false))
  }

  @Test fun anEndAlarmInsideAMovedWindowStaysDark() {
    assertEquals(emptyList<String>(), deliverEnd("overnight_end_min" to minuteFromNow(60)))
  }

  @Test fun theEndAlarmDoesNotCoverAScreenInUse() {
    assertEquals(emptyList<String>(), deliverEnd(interactive = true))
  }

  // The window turned off or moved while the panel is dark: no end alarm will come.

  @Test fun turningTheWindowOffWhileItIsDarkLightsAnAlwaysOnPanel() {
    assertEquals(listOf("lock", "wake", "activity"), changeWhileDark { ScreensaverConfig.setOvernightEnabled(it, false) })
  }

  @Test fun movingTheEndIntoThePastWhileItIsDarkLightsAnAlwaysOnPanel() {
    assertEquals(listOf("lock", "wake", "activity"),
        changeWhileDark { ScreensaverConfig.setOvernightEndMin(it, minuteFromNow(-1)) })
  }

  @Test fun turningTheWindowOffLeavesAPresencePanelDark() {
    assertEquals(listOf("lock"), changeWhileDark("presence_mode" to FrameMode.PRESENCE.name) {
      ScreensaverConfig.setOvernightEnabled(it, false)
    })
  }

  @Test fun aPanelTheWindowDidNotDarkenIsNotLitByASettingsChange() {
    assertEquals(emptyList<String>(), run("overnight_enabled" to false) { SleepScheduler.applyOvernightNow(it) })
  }

  @Test fun aPanelLitAndSwitchedOffAgainInsideTheWindowStaysOff() {
    val effects = run(*darkNow, interactive = true) { context ->
      deliver(context, SleepScheduler.ACTION_OVERNIGHT_START)
      SleepScheduler.onScreenOn(context)
      ScreensaverConfig.setOvernightEnabled(context, false)
      Mockito.`when`(context.getSystemService(PowerManager::class.java).isInteractive).thenReturn(false)
      SleepScheduler.applyOvernightNow(context)
    }
    assertEquals(listOf("lock"), effects)
  }

  @Test fun aCallKeepsTheScreenWhenTheWindowIsTurnedOff() {
    assertFalse(OvernightEnd.wakesPanelAfterChange(darkAlwaysOn.copy(overnightEnabled = false,
        screenOwnedElsewhere = true), darkByWindow = true))
  }

  private val darkNow: Array<Pair<String, Any?>>
    get() = arrayOf("overnight_start_min" to minuteFromNow(-60), "overnight_end_min" to minuteFromNow(60))

  private fun changeWhileDark(vararg saved: Pair<String, Any?>, change: (Context) -> Unit): List<String> =
      run(*darkNow, *saved) { context ->
        deliver(context, SleepScheduler.ACTION_OVERNIGHT_START)
        change(context)
        SleepScheduler.applyOvernightNow(context) // what every settings write path calls
      }

  private fun deliver(context: Context, action: String) {
    val intent = Mockito.mock(Intent::class.java)
    Mockito.`when`(intent.action).thenReturn(action)
    SleepReceiver().onReceive(context, intent)
  }

  private fun deliverEnd(vararg saved: Pair<String, Any?>, interactive: Boolean = false): List<String> =
      run(*saved, interactive = interactive) { deliver(it, SleepScheduler.ACTION_OVERNIGHT_END) }

  private fun minuteFromNow(delta: Int): Int = Calendar.getInstance().let {
    Math.floorMod(it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) + delta, 24 * 60)
  }

  private fun run(vararg saved: Pair<String, Any?>, interactive: Boolean = false, act: (Context) -> Unit): List<String> {
    val effects = mutableListOf<String>()
    val prefs = ScreensaverTestPrefs(mapOf<String, Any?>(
        "enabled" to true, "overnight_enabled" to true, "overnight_night_clock" to false,
        "presence_mode" to FrameMode.ALWAYS_ON.name,
        "overnight_start_min" to minuteFromNow(-480), "overnight_end_min" to minuteFromNow(-1)) + saved)
    val context = prefs.context
    val power = Mockito.mock(PowerManager::class.java)
    val lock = Mockito.mock(PowerManager.WakeLock::class.java)
    Mockito.`when`(context.contentResolver).thenReturn(Mockito.mock(ContentResolver::class.java))
    Mockito.`when`(context.getSystemService(AlarmManager::class.java)).thenReturn(Mockito.mock(AlarmManager::class.java))
    Mockito.`when`(context.getSystemService(PowerManager::class.java)).thenReturn(power)
    Mockito.`when`(power.isInteractive).thenReturn(interactive)
    Mockito.`when`(power.newWakeLock(Mockito.anyInt(), Mockito.anyString())).thenReturn(lock)
    Mockito.doAnswer { effects += "wake"; null }.`when`(lock).acquire(Mockito.anyLong())
    Mockito.doAnswer { effects += "activity"; null }.`when`(context).startActivity(Mockito.any(Intent::class.java))
    val admin = Mockito.mock(DevicePolicyManager::class.java)
    Mockito.`when`(context.getSystemService(DevicePolicyManager::class.java)).thenReturn(admin)
    Mockito.`when`(admin.isAdminActive(Mockito.any(ComponentName::class.java))).thenReturn(true)
    Mockito.doAnswer { effects += "lock"; null }.`when`(admin).lockNow()
    PinnedAppScreensaver.release() // another test's pin would take the frame
    SleepSchedulerMemory.forget()
    // A swallowed launch failure belongs in the assertion message, not in a mocked log.
    Mockito.mockStatic(Log::class.java, Answer<Any?> { call ->
      if (call.method.name == "w") effects += "warning: ${call.arguments.drop(1).joinToString()}"
      if (call.method.returnType == Integer.TYPE) 0 else null
    }).use {
      Mockito.mockStatic(Settings.Secure::class.java).use {
        Mockito.mockStatic(PendingIntent::class.java).use {
          Mockito.mockConstruction(ComponentName::class.java).use {
            Mockito.mockConstruction(Intent::class.java,
                Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)).use {
              // Both loopers read null: the launch runs here, as it does on the main thread.
              Mockito.mockStatic(Looper::class.java).use { try { act(context) } finally { SleepSchedulerMemory.forget() } }
            }
          }
        }
      }
    }
    return effects
  }
}
