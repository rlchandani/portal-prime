/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole sunrises on a clock of their own: how often the light changes, by how much, and when. */
class WakeLightRampTest {
  /** One sunrise shown from [from] ms into its ramp; every wait takes [late] ms longer than asked. */
  private class Sunrise(minutes: Int, chime: Boolean = true, from: Long = 0L, private val late: Long = 0L,
      onMs: Long = (minutes + WakeLightState.HOLD_MINUTES) * 60_000L) {
    val light = WakeLightState.Light(minutes, chime, sinceMs = 5_000L)
    val rampMs = minutes * 60_000L
    val levels = mutableListOf<Pair<Long, Float>>()
    val colours = mutableListOf<Pair<Long, Color>>()
    val chimes = mutableListOf<Long>()
    var looks = 0
    var endedAt = -1L
    private var elapsed = from

    init {
      runBlocking {
        driveWakeLight(light, stillOn = { elapsed < onMs },
            onColour = { looks++; if (colours.lastOrNull()?.second != it) colours += elapsed to it },
            onBrightness = { levels += elapsed to it },
            takeChime = { chimes.isEmpty() && WakeLightState.chimeDue(light, it) },
            playChime = { chimes += elapsed },
            now = { light.sinceMs + elapsed }, wait = { elapsed += it + late })
      }
      endedAt = elapsed
    }
  }

  private fun panelStep(level: Float) = (level * 255f).toInt()

  private fun levelsApart(a: Color, b: Color): Int =
      listOf(a.red to b.red, a.green to b.green, a.blue to b.blue)
          .maxOf { (x, y) -> abs((x * 255f).roundToInt() - (y * 255f).roundToInt()) }

  private fun largestColourStep(colours: List<Color>) = colours.zipWithNext(::levelsApart).max()

  /** The colours of a look every 100 ms, as the light had before. */
  private fun coloursTenTimesASecond(rampMs: Long) =
      (0L..rampMs step 100L).map { wakeLightColour(it / rampMs.toFloat()) }

  @Test fun theBrightnessIsSetOncePerStepOfThePanel() {
    listOf(1, 20, 60).forEach { minutes ->
      val steps = Sunrise(minutes).levels.map { panelStep(it.second) }
      assertEquals("$minutes min", (12..255).toList(), steps)
    }
  }

  @Test fun theColourNeverJumpsFurtherThanItDidTenTimesASecond() {
    listOf(1, 20, 60).forEach { minutes ->
      val sunrise = Sunrise(minutes)
      val largest = largestColourStep(sunrise.colours.map { it.second })
      val before = largestColourStep(coloursTenTimesASecond(sunrise.rampMs))
      assertTrue("$minutes min: $largest, was $before", largest <= before)
      if (minutes > 1) assertEquals("$minutes min", 1, largest)
    }
  }

  @Test fun aLongRampIsLookedAtFarLessOften() {
    listOf(20, 60).forEach { minutes ->
      val sunrise = Sunrise(minutes)
      val holdLooks = WakeLightState.HOLD_MINUTES * 60 / 5
      assertTrue("$minutes min: ${sunrise.looks}", sunrise.looks - holdLooks <= 2_100)
      assertTrue("$minutes min: ${sunrise.colours.size}", sunrise.colours.size < 900)
    }
  }

  @Test fun itStartsAndEndsExactlyWhereItDid() {
    val sunrise = Sunrise(20)
    assertEquals(0L to 0.05f, sunrise.levels.first())
    assertEquals(1f, sunrise.levels.last().second, 0f)
    assertEquals(sunrise.rampMs, sunrise.levels.last().first)
    assertTrue(levelsApart(Color(0xFF2A0E00), sunrise.colours.first().second) <= 1)
    assertTrue(levelsApart(Color(0xFFFFF4E0), sunrise.colours.last().second) <= 1)
  }

  /** A look every 100 ms was at most that late; so is this, whatever the looks in between fall on. */
  @Test fun theChimeFullLightAndTheEndComeWhenTheyDid() {
    val late = 7L
    listOf(1, 7, 20, 33, 60).forEach { minutes ->
      val sunrise = Sunrise(minutes, late = late)
      val chimeLate = sunrise.chimes.single() - sunrise.rampMs * 85 / 100
      assertTrue("$minutes min: chime $chimeLate ms late", chimeLate in 0..100 + late)
      val fullLate = sunrise.levels.last().first - sunrise.rampMs
      assertTrue("$minutes min: full $fullLate ms late", fullLate in 0..100 + late)
      val endLate = sunrise.endedAt - WakeLightState.totalMs(sunrise.light)
      assertTrue("$minutes min: end $endLate ms late", endLate in 0..5_000 + late)
    }
  }

  @Test fun theOneMinutePreviewIsLookedAtTenTimesASecond() {
    val fullMs = SunrisePreview.RAMP_MINUTES * 60_000L
    val preview = Sunrise(SunrisePreview.RAMP_MINUTES, onMs = fullMs + SunrisePreview.HOLD_MS)
    assertEquals(601, preview.looks)
    assertEquals(fullMs + SunrisePreview.HOLD_MS, preview.endedAt)
  }

  @Test fun aLightRebuiltByTurningThePortalIsSetAtOnce() {
    val turned = Sunrise(20, from = 10 * 60_000L)
    assertEquals(10 * 60_000L, turned.levels.first().first)
    assertEquals(0.525f, turned.levels.first().second, 0.0001f)
    val held = Sunrise(20, from = 25 * 60_000L)
    assertEquals(listOf(25 * 60_000L to 1f), held.levels)
  }

  @Test fun withoutAChimeNothingPlays() {
    assertEquals(emptyList<Long>(), Sunrise(20, chime = false).chimes)
  }
}
