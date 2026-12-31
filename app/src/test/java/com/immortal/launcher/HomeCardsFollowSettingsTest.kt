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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The World clock and Weather cards show a change made on the phone while Home stays open. */
class HomeCardsFollowSettingsTest {
  private class Owner : LifecycleOwner {
    val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    override val lifecycle: Lifecycle get() = registry
  }

  /** Storage that tells its listeners, as Android's does. */
  private class Listened(private val store: ScreensaverTestPrefs = ScreensaverTestPrefs()) : SharedPreferences by store {
    val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {
      l?.let { listeners.add(it) }
    }
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {
      listeners.remove(l)
    }
    fun tell() = listeners.toList().forEach { it.onSharedPreferenceChanged(this, null) }
  }

  private val prefs = Listened()
  private val context = Mockito.mock(Context::class.java).also {
    Mockito.`when`(it.applicationContext).thenReturn(it)
    Mockito.`when`(it.getSharedPreferences(ImmortalSettings.PREFS, Context.MODE_PRIVATE)).thenReturn(prefs)
  }

  private fun fromThePhone(key: String, value: String) {
    prefs.edit().putString(key, value).apply()
    prefs.tell()
  }

  /** Home stays open the whole time: it never resumes again. */
  private fun home(content: @Composable () -> Unit, test: suspend (suspend () -> Unit) -> Unit) {
    val owner = Owner()
    Mockito.mockStatic(DateFormat::class.java).use {
      HomeComposition().run({
        CompositionLocalProvider(LocalContext provides context, LocalLifecycleOwner provides owner) { content() }
      }, test)
    }
    assertTrue("listeners left behind", prefs.listeners.isEmpty())
  }

  @Test fun theClocksFollow() {
    prefs.edit().putString("world_clock_zones", "Europe/London").apply()
    var shown = emptyList<String>()
    home({ shown = rememberWorldClocks().value.map { it.zone } }) { settle ->
      settle()
      assertEquals(listOf("Europe/London"), shown)
      fromThePhone("world_clock_zones", "Europe/London,Asia/Tokyo")
      settle()
      assertEquals(listOf("Europe/London", "Asia/Tokyo"), shown)
    }
  }

  @Test fun theTimeFormatFollows() {
    prefs.edit().putString("clock_format", ImmortalSettings.CLOCK_12).apply()
    var use24 = true
    home({ use24 = rememberUse24OnHome() }) { settle ->
      settle()
      assertFalse(use24)
      fromThePhone("clock_format", ImmortalSettings.CLOCK_24)
      settle()
      assertTrue(use24)
    }
  }

  @Test fun theTemperatureUnitFollows() {
    prefs.edit().putString("weather_unit", ImmortalSettings.UNIT_C).apply()
    var fahrenheit = true
    home({ fahrenheit = rememberFahrenheitOnHome().value }) { settle ->
      settle()
      assertFalse(fahrenheit)
      fromThePhone("weather_unit", ImmortalSettings.UNIT_F)
      settle()
      assertTrue(fahrenheit)
      fromThePhone("weather_unit", ImmortalSettings.UNIT_C)
      settle()
      assertFalse(fahrenheit)
    }
  }

  /** The cards draw, which can't be run here, so that they use the followed settings is read from their source. */
  @Test fun theCardsUseTheFollowedSettings() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    val clock = File(root, "HomeClockWidgets.kt").readText()
        .substringAfter("fun ImmortalWorldClockWidget(").substringBefore("private fun WorldClockCaption(")
    val weather = File(root, "ApprovedHomeWeather.kt").readText()
        .substringAfter("fun ApprovedHomeWeather(").substringBefore("fun rememberFahrenheitOnHome(")
    for (live in listOf("val clocks by rememberWorldClocks()", "val use24 = rememberUse24OnHome()")) assertTrue(live, live in clock)
    for (live in listOf("var fahrenheit by rememberFahrenheitOnHome()", "val use24Hour = rememberUse24OnHome()",
        "val mode by rememberPreferenceSnapshot(")) assertTrue(live, live in weather)
  }
}
