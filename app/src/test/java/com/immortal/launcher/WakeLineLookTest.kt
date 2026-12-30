/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The line on the sunrise light, over every page colour of the ramp. */
class WakeLineLookTest {
  private val pages = (0..2_000).map { wakeLightColour(it / 2_000f) }

  private fun pillOn(page: Color) = wakeLineLook(page).pill.compositeOver(page)

  /** The ink as it is seen: over the pill, over the page. */
  private fun inkOn(page: Color) = wakeLineLook(page).ink.compositeOver(pillOn(page))

  private fun contrast(a: Color, b: Color): Float {
    val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
    return (light + 0.05f) / (dark + 0.05f)
  }

  @Test fun theLineReadsAtEveryStepOfTheRamp() {
    pages.forEachIndexed { step, page ->
      val contrast = contrast(inkOn(page), pillOn(page))
      assertTrue("step $step: $contrast", contrast >= 4.5f)
    }
  }

  @Test fun theLineChangesOnceAndEndsDarkOnLight() {
    val looks = pages.map(::wakeLineLook)
    assertEquals(WakeLineLook.DIM, looks.first())
    assertEquals(WakeLineLook.LIT, looks.last())
    assertEquals(1, looks.zipWithNext().count { (a, b) -> a != b })
  }

  /** The line used to be white at 80 % on a black pill at 20 %. */
  @Test fun onTheDarkPageTheLineGivesHalfTheLightItDid() {
    val page = pages.first()
    val before = Color(0xCCFFFFFF).compositeOver(Color(0x33000000).compositeOver(page))
    val now = inkOn(page).luminance()
    assertTrue("$now, was ${before.luminance()}", now <= before.luminance() * 0.55f)
    assertTrue("the pill is no lighter than the page", pillOn(page).luminance() <= page.luminance())
  }
}
