/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.text.format.DateFormat
import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

/** Home Control's times follow the household's clock setting, on this screen and on the phone. */
class CcClockTest {
  @get:Rule val tmp = TemporaryFolder()
  private lateinit var locale: Locale
  private lateinit var zone: TimeZone

  @Before fun save() {
    locale = Locale.getDefault(); zone = TimeZone.getDefault()
    Locale.setDefault(Locale.US); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    CcClock.use24 = false
  }

  @After fun restore() {
    CcClock.use24 = false
    Locale.setDefault(locale); TimeZone.setDefault(zone)
  }

  private fun at(time: String) = ZonedDateTime.parse("2026-12-04T$time:00Z").toInstant().toEpochMilli()

  @Test fun ccTimeInBothFormats() {
    val times = listOf("00:00", "07:05", "12:00", "19:42")
    assertEquals(listOf("12:00 am", "7:05 am", "12:00 pm", "7:42 pm"), times.map { ccTime(at(it)) })
    CcClock.use24 = true
    assertEquals(times, times.map { ccTime(at(it)) })
  }

  @Test fun theSentencesThatUseItKeepTheirWords() {
    val garage = CcEntity("cover.garage", "closed", mapOf("device_class" to "garage"), lastChanged = at("19:42"))
    val state = CcUiState(entities = mapOf(garage.id to garage), now = at("21:00"))
    assertEquals("Closed at 7:42 pm", CcSlices.garageSince(state, garage))
    CcClock.use24 = true
    assertEquals("Closed at 19:42", CcSlices.garageSince(state, garage))
    assertEquals("Friday evening · 19:42", ccSubtitle(at("19:42")))
  }

  @Test fun thePhoneGetsTheSameTimes() {
    val leak = CcEntity("binary_sensor.sink_leak", "on", mapOf("device_class" to "moisture"), lastChanged = at("19:42"))
    val state = CcUiState(entities = mapOf(leak.id to leak), connection = CcConnection(CcPhase.LIVE))
    fun body() = CcRemoteSlices.alertsJson(state, at("21:00")).getJSONObject(0).getString("body")
    assertTrue(body(), body().endsWith("7:42 pm"))
    CcClock.use24 = true
    assertTrue(body(), body().endsWith("19:42"))
  }

  /** Settings as Android keeps them: one object per file, telling its listeners. */
  private class Saved(var format: String) {
    val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    val prefs: SharedPreferences = mock(SharedPreferences::class.java, Answer<Any?> { call ->
      when (call.method.name) {
        "getString" -> if (call.arguments[0] == "clock_format") format else call.arguments[1]
        "registerOnSharedPreferenceChangeListener" -> {
          listeners += call.arguments[0] as SharedPreferences.OnSharedPreferenceChangeListener; null
        }
        else -> Mockito.RETURNS_DEFAULTS.answer(call)
      }
    })
    val context: Context = mock(Context::class.java)
    init { `when`(context.getSharedPreferences(ImmortalSettings.PREFS, Context.MODE_PRIVATE)).thenReturn(prefs) }

    fun change(to: String) { format = to; listeners.toList().forEach { it.onSharedPreferenceChanged(prefs, "clock_format") } }
  }

  @Test fun aSettingChangedWhileTheScreenIsOpenIsFollowed() {
    Mockito.mockStatic(DateFormat::class.java).use {
      val saved = Saved(ImmortalSettings.CLOCK_24)
      CcClock.follow(saved.context)
      assertTrue(CcClock.use24)
      saved.change(ImmortalSettings.CLOCK_12)
      assertEquals("7:42 pm", ccTime(at("19:42")))
      saved.change(ImmortalSettings.CLOCK_24)
      assertEquals("19:42", ccTime(at("19:42")))
      CcClock.follow(saved.context)
      assertEquals("one listener however often a screen or a phone looks", 1, saved.listeners.size)
    }
  }

  @Test fun openingHomeControlOrAPhoneLookingReadsTheSetting() {
    Mockito.mockStatic(DateFormat::class.java).use {
      val h = CcGoldenHarness(tmp.newFolder(), JSONObject())
      try {
        fun save(format: String) = h.prefs(ImmortalSettings.PREFS).edit().putString("clock_format", format).apply()
        save(ImmortalSettings.CLOCK_24)
        h.start()
        ControlCenter.install(h.context)
        assertTrue("the app started", CcClock.use24)
        CcClock.use24 = false
        ControlCenter.setVisible(h.context, true)
        assertTrue("a screen opened", CcClock.use24)
        save(ImmortalSettings.CLOCK_12)
        ControlCenter.remoteWatch(h.context)
        assertEquals("a phone looked", false, CcClock.use24)
      } finally {
        h.close()
      }
    }
  }
}
