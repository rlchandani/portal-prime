/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.Mockito

/** The chimes are armed after Home's first frame, and arming them a second time changes nothing. */
class ChimeStartupTest {
  /** The app itself can't start in these tests, so the place of the step is checked in the source. */
  @Test fun theChimesAreOneStepAfterTheFirstFrame() {
    val app = File("src/main/java/com/immortal/launcher/ImmortalApp.kt").readText()
    val before = app.substringAfter("private fun installBeforeFirstFrame()").substringBefore("\n  }\n")
    val after = app.substringAfter("private fun deferredSteps()").substringBefore("\n  )\n")
    assertFalse("ChimeScheduler" in before)
    assertEquals(1, Regex("StartupStep\\(\"Chimes\"\\) \\{ ChimeScheduler\\.reschedule\\(this\\) \\}").findAll(after).count())
    assertEquals("nowhere else", 1, Regex("ChimeScheduler\\.").findAll(app).count())
  }

  /** A chime starts the process: its receiver arms the next one, then the step runs. */
  @Test fun theReceiverAndThenTheStepLeaveOneAlarmAtTheSameTime() {
    val armed = ArrayList<Pair<PendingIntent, Long>>()
    var cancelled = 0
    val context = hourlyOn(armed) { cancelled++ }
    val pending = Mockito.mock(PendingIntent::class.java)
    Mockito.mockConstruction(Intent::class.java, Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)).use {
      Mockito.mockStatic(PendingIntent::class.java).use { intents ->
        intents.`when`<PendingIntent> {
          PendingIntent.getBroadcast(Mockito.eq(context), Mockito.eq(HOURLY_RC), Mockito.any(Intent::class.java), Mockito.anyInt())
        }.thenReturn(pending)
        armTwiceInOneHour(context, armed)
      }
    }
    assertEquals(2, armed.size)
    assertEquals("the same alarm at the same time, so the second replaces the first", 1, armed.distinct().size)
    assertEquals(0, cancelled)
  }

  /** Again if the hour turned in between: then the two rightly differ. */
  private fun armTwiceInOneHour(context: Context, armed: MutableList<Pair<PendingIntent, Long>>) {
    do {
      armed.clear()
      val hour = System.currentTimeMillis() / HOUR_PART_MS
      ChimeScheduler.rearmHourly(context)
      ChimeScheduler.reschedule(context)
    } while (System.currentTimeMillis() / HOUR_PART_MS != hour)
  }

  private fun hourlyOn(armed: MutableList<Pair<PendingIntent, Long>>, cancel: () -> Unit): Context {
    val prefs: SharedPreferences = ScreensaverTestPrefs(mapOf("hourly_chime_on" to true))
    val manager = Mockito.mock(AlarmManager::class.java) { call ->
      when (call.method.name) {
        "setExactAndAllowWhileIdle" -> armed += (call.arguments[2] as PendingIntent) to (call.arguments[1] as Long)
        "cancel" -> cancel()
      }
      null
    }
    return Mockito.mock(Context::class.java).also { c ->
      Mockito.`when`(c.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(prefs)
      Mockito.`when`(c.getSystemService(AlarmManager::class.java)).thenReturn(manager)
    }
  }

  private companion object {
    const val HOURLY_RC = 2001
    /** A quarter of an hour: every time zone's hour turns on one of these. */
    const val HOUR_PART_MS = 15 * 60_000L
  }
}
