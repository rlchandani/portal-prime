/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.SettingsPresentation
import com.immortal.launcher.settings.SettingsSyncCatalog
import com.immortal.launcher.settings.TimerFavouritesSettings
import com.immortal.launcher.settings.effectiveScope
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** "Timers you use often": a timer named and started twice on Home gets its own button. */
class TimerFavouritesTest {
  private val none = emptyList<TimerFavourite>()

  private fun List<TimerFavourite>.start(name: String, minutes: Int = 10, times: Int = 1): List<TimerFavourite> =
      (1..times).fold(this) { used, _ -> TimerFavourites.started(used, name, minutes * MINUTE) }

  private fun List<TimerFavourite>.names() = TimerFavourites.chips(this).map { it.name }

  @Test fun onceIsNoChipAndTwiceIsOne() {
    val once = none.start("Pasta")
    assertTrue(TimerFavourites.chips(once).isEmpty())
    assertEquals(listOf(TimerFavourite("Pasta", 10 * MINUTE, 2)), TimerFavourites.chips(once.start("Pasta")))
  }

  @Test fun twoSpellingsAreOneTimerAndTheLastOneShows() {
    assertEquals(listOf("PASTA"), none.start("pasta").start("Pasta ").start("  PASTA").names())
    assertEquals(3, none.start("pasta").start("Pasta ").start("  PASTA").single().uses)
    assertEquals("an accent typed as two characters", 1, none.start("Cr\u00E8me").start("Cre\u0300me").size)
  }

  @Test fun anotherLengthIsAnotherTimer() {
    assertTrue(TimerFavourites.chips(none.start("Pasta", 10).start("Pasta", 12)).isEmpty())
  }

  @Test fun aTimerWithoutANameIsNotCounted() {
    listOf("", "   ", SharedTimer.DEFAULT_NAME, "timer ").forEach { assertEquals(none, none.start(it, times = 3)) }
    assertEquals(none, TimerFavourites.started(none, "Pasta", 0L))
  }

  @Test fun theMostUsedComeFirstAndAtMostThree() {
    val used = none.start("Tea", times = 2).start("Eggs", times = 4).start("Rice", times = 3).start("Pasta", times = 2)
    assertEquals("equal ones: the last started first", listOf("Eggs", "Rice", "Pasta"), used.names())
    assertEquals(listOf("Eggs", "Tea", "Rice"), used.start("Tea").names())
  }

  @Test fun aRemovedOneNeedsTwoNewStarts() {
    val used = none.start("Tea", times = 5).start("Eggs", times = 2)
    val left = TimerFavourites.removed(used, used.first { it.name == "Tea" })
    assertEquals(listOf("Eggs"), left.names())
    assertEquals(listOf("Eggs"), left.start("Tea").names())
    assertEquals(listOf("Tea", "Eggs"), left.start("Tea", times = 2).names())
  }

  @Test fun manyOneTimeTimersNeverPushOutAUsedOne() {
    val used = (1..100).fold(none.start("Pasta", times = 2)) { all, i -> all.start("Once $i") }
    assertEquals(TimerFavourites.MAX_KEPT, used.size)
    assertEquals(listOf("Pasta"), used.names())
    assertEquals("the newest is kept", "Once 100", used.first().name)
  }

  @Test fun onTheOpenPageNoButtonTradesPlaces() {
    val before = TimerFavourites.chips(none.start("Tea", times = 2).start("Eggs", times = 2))
    assertEquals(listOf("Eggs", "Tea"), before.map { it.name })
    val now = TimerFavourites.chips(none.start("Eggs", times = 2).start("Tea", times = 3).start("Rice", times = 4))
    assertEquals(listOf("Eggs", "Tea", "Rice"), TimerFavourites.inPlace(before, now).map { it.name })
    assertEquals("the count is the new one", 3, TimerFavourites.inPlace(before, now)[1].uses)
    assertEquals("a removed one goes", listOf("Tea"), TimerFavourites.inPlace(before, now.filter { it.name == "Tea" }).map { it.name })
  }

  @Test fun theLengthIsSaidWhole() {
    val said = mapOf(10 * MINUTE to "10 min", 45_000L to "45 s", 90_000L to "1 min 30 s", 60 * MINUTE to "1 h", 95 * MINUTE to "1 h 35 min")
    said.forEach { (ms, text) -> assertEquals(text, TimerFavourites.length(ms)) }
  }

  // --- saved on this Portal ---

  @Test fun chipsAreThereAfterARestart() {
    val portal = PrefsPortal()
    TimerFavouritesConfig.setEnabled(portal.context, true)
    repeat(2) { TimerFavouritesConfig.started(portal.context, "Pasta", 10 * MINUTE) }
    val saved = portal.prefs(TimerFavouritesConfig.PREFS).getString(TimerFavouritesConfig.KEY_USED, null)
    val restarted = PrefsPortal()
    TimerFavouritesConfig.setEnabled(restarted.context, true)
    restarted.prefs(TimerFavouritesConfig.PREFS).edit().putString(TimerFavouritesConfig.KEY_USED, saved).apply()
    val chip = TimerFavouritesConfig.chips(restarted.context).single()
    assertEquals(TimerFavourite("Pasta", 10 * MINUTE, 2), chip)
    TimerFavouritesConfig.remove(restarted.context, chip)
    assertTrue(TimerFavouritesConfig.chips(restarted.context).isEmpty())
  }

  @Test fun switchedOffNothingIsKeptOrShown() {
    val portal = PrefsPortal()
    repeat(3) { TimerFavouritesConfig.started(portal.context, "Pasta", 10 * MINUTE) }
    assertNull(portal.prefs(TimerFavouritesConfig.PREFS).getString(TimerFavouritesConfig.KEY_USED, null))
    TimerFavouritesConfig.setEnabled(portal.context, true)
    repeat(2) { TimerFavouritesConfig.started(portal.context, "Pasta", 10 * MINUTE) }
    TimerFavouritesConfig.setEnabled(portal.context, false)
    assertTrue(TimerFavouritesConfig.chips(portal.context).isEmpty())
    assertFalse("the names are gone", portal.prefs(TimerFavouritesConfig.PREFS).contains(TimerFavouritesConfig.KEY_USED))
    TimerFavouritesConfig.setEnabled(portal.context, true)
    assertTrue("and stay gone", TimerFavouritesConfig.chips(portal.context).isEmpty())
  }

  @Test fun aDamagedTimerCostsOnlyItself() {
    val pasta = TimerFavourite("Pasta", 10 * MINUTE, 2)
    val rice = TimerFavourite("Rice", 12 * MINUTE, 3)
    val good = TimerFavourites.encode(listOf(pasta, rice))
    assertEquals(SavedRows.Read(listOf(pasta, rice), false), TimerFavourites.read(good))
    val junk = good.dropLast(1) + ",7,{\"name\":\"Tea\"}]"
    val twice = good.dropLast(1) + "," + good.drop(1)
    for (raw in listOf(junk, twice, good.dropLast(1), good.dropLast(1) + ",{\"na"))
      assertEquals(raw, SavedRows.Read(listOf(pasta, rice), true), TimerFavourites.read(raw))
  }

  @Test fun damagedDataIsNoChipsAndALogLineWithoutNames() {
    val good = TimerFavourites.encode(listOf(TimerFavourite("Pasta", 10 * MINUTE, 2)))
    val damaged = listOf("Pasta", good.dropLast(3), "{}", good.replace("600000", "-1"), good.replace("\"Pasta\"", "\" \""),
        good.replace("\"uses\"", "\"Pasta\""))
    for (raw in damaged) {
      val context = PrefsPortal().also {
        TimerFavouritesConfig.setEnabled(it.context, true)
        it.prefs(TimerFavouritesConfig.PREFS).edit().putString(TimerFavouritesConfig.KEY_USED, raw).apply()
      }.context
      val lines = mutableListOf<String>()
      Mockito.mockStatic(Log::class.java).use { log ->
        log.`when`<Int> { Log.w(Mockito.anyString(), Mockito.anyString()) }.thenAnswer { lines += it.getArgument<String>(1); 0 }
        assertTrue(raw, TimerFavouritesConfig.chips(context).isEmpty())
        assertEquals(raw, 1, lines.size)
        assertFalse(lines.single(), "Pasta" in lines.single())
        repeat(2) { TimerFavouritesConfig.started(context, "Tea", 4 * MINUTE) }
        assertEquals("it works again after that", listOf("Tea"), TimerFavouritesConfig.chips(context).map { it.name })
      }
    }
  }

  /** Voice, the phone and Tools start timers through [SharedTimers]; counting there would count them too. */
  @Test fun onlyHomeCountsStarts() {
    val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
    val counting = root.walkTopDown().filter { it.extension == "kt" && "TimerFavouritesConfig.started(" in it.readText() }
    assertEquals(listOf("SharedTimersHome.kt"), counting.map { it.name }.toList())
  }

  // --- the switch ---

  @Test fun itIsOffUntilSomebodyTurnsItOn() {
    val context = PrefsPortal().context
    assertFalse(TimerFavouritesConfig.load(context).enabled)
    assertEquals(setOf("enabled"), TimerFavouritesSettings.domain.apply(context, JSONObject().put("enabled", true)))
    assertTrue(TimerFavouritesConfig.load(context).enabled)
  }

  @Test fun theSwitchIsExperimentalOnThisPortalOnlyAndExplainsItself() {
    val spec = TimerFavouritesSettings.domain.specs.single() as BoolSpec<*>
    assertSame(FeatureRegistry.TIMER_FAVOURITES, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.TIMER_FAVOURITES.stage)
    assertNull(FeatureRegistry.TIMER_FAVOURITES.evidenceVersion)
    assertFalse(spec.effectiveScope.synced)
    assertTrue("timerfavourites.enabled" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(SettingsPageIds.HOME, settingsControlHome("timerfavourites.enabled"))
    assertEquals(spec.help, SettingsPresentation.conciseHelp("timerfavourites", spec.key, spec.help))
    assertTrue("hold a button to remove it" in spec.help.orEmpty())
    assertTrue("the card reads it on the main thread", TimerFavouritesConfig.PREFS in StartupPrefsWarmup.FILES)
  }

  private companion object {
    const val MINUTE = 60_000L
  }
}
