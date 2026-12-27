/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.SettingsDomains
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class FeatureStatusTest {
  private val base = FeatureStatus("x", "X", FeatureStage.EXPERIMENTAL, "Not tried yet.")

  @Test fun everyShippedEntryIsValid() =
      assertEquals(emptyList<String>(), FeatureRegistry.problems(FeatureRegistry.all))

  @Test fun stableWithoutEvidenceIsRefused() {
    val stable = base.copy(stage = FeatureStage.STABLE)
    listOf(stable, stable.copy(evidenceVersion = "1.380"), stable.copy(evidenceDate = "2026-12-22"),
        stable.copy(evidenceVersion = " ", evidenceDate = "2026-12-22")).forEach {
      assertEquals(listOf("x: Stable needs an evidence version and date"), FeatureRegistry.problems(listOf(it)))
    }
    assertTrue(FeatureRegistry.problems(
        listOf(stable.copy(evidenceVersion = "1.380", evidenceDate = "2026-12-22"))).isEmpty())
  }

  @Test fun badDatesDuplicatesAndFragmentsAreRefused() {
    assertEquals(1, FeatureRegistry.problems(listOf(base.copy(evidenceDate = "22 Dec"))).size)
    assertEquals(listOf("x: listed twice"), FeatureRegistry.problems(listOf(base, base)))
    assertEquals(1, FeatureRegistry.problems(listOf(base.copy(note = "untested"))).size)
  }

  @Test fun theStatusIsSpokenInWordsWithItsEvidence() {
    assertEquals("Status: Experimental. Not tried yet.", base.spoken)
    assertEquals("Status: Stable. Works. Checked: version 1.380, 2026-12-22.",
        base.copy(stage = FeatureStage.STABLE, note = "Works.", evidenceVersion = "1.380",
            evidenceDate = "2026-12-22").spoken)
  }

  @Test fun aSwitchCarriesItsStatusToThePhoneRemote() {
    val spec = BoolSpec<Boolean>("k", "K", get = { it }, set = { _, _ -> }, help = "Does a thing.", feature = base)
    val meta = spec.metaJson(Mockito.mock(Context::class.java), false)
    assertEquals("Does a thing. Status: Experimental. Not tried yet.", meta.getString("help"))
    assertEquals("Experimental", meta.getString("status"))
    val plain = BoolSpec<Boolean>("k", "K", get = { it }, set = { _, _ -> }, help = "Does a thing.")
    assertFalse(plain.metaJson(Mockito.mock(Context::class.java), false).has("status"))
  }

  @Test fun everyEntryIsShownBesideASwitch() {
    val shown = SettingsDomains.all.flatMap { it.specs }.mapNotNull { (it as? BoolSpec<*>)?.feature }
    assertEquals(FeatureRegistry.all.toSet() - FeatureRegistry.withoutSwitch, shown.toSet())
  }

  /** The camera limit measured on a Portal+ is told before anyone turns the wave on, here and on the phone remote. */
  @Test fun theWaveSwitchSaysWhatItCannotDoYet() {
    val wave = SettingsDomains.all.flatMap { it.specs }.filterIsInstance<BoolSpec<*>>().single { it.key == "gestureWave" }
    assertEquals(FeatureStage.EXPERIMENTAL, wave.feature?.stage)
    assertTrue("7 seconds" in wave.feature!!.note && "Hey Jarvis" in wave.feature!!.note)
  }

  /** Opt-in features with no switch still show their status where people find them. */
  @Test fun entriesWithoutASwitchAreShownWhereTheyAreFound() {
    assertTrue(FeatureRegistry.all.containsAll(FeatureRegistry.withoutSwitch))
    val pickable = HomeWidgetPicker.more(advanced = true, photoMemoryAllowed = true).mapNotNull(HomeWidgetPicker::status)
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    assertTrue("FeatureStatusNote(FeatureRegistry.WORLD_CLOCK_SEARCH" in File(root, "WorldClockSettingsContent.kt").readText())
    assertTrue("feature = FeatureRegistry.ROOM_PICTURE" in File(root, "RoomLookSettings.kt").readText())
    assertEquals(FeatureRegistry.withoutSwitch,
        (pickable + FeatureRegistry.WORLD_CLOCK_SEARCH + FeatureRegistry.ROOM_PICTURE).toSet())
  }
}
