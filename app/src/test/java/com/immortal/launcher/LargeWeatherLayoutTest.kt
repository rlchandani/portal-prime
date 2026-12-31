/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import com.immortal.launcher.ui.clock.DigitalClockGeometry
import com.immortal.launcher.ui.clock.DigitalClockTimeFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/**
 * "Larger weather" laid out with the real advance widths of the Portals' Roboto (units of 1/2048 em, read from the
 * fonts), on every screen, for every clock face: the line is never cut off and meets neither the now-playing card, the
 * photo caption nor the calendar.
 */
class LargeWeatherLayoutTest {
  /** The wider of Roboto Light and Regular for each character. */
  private val advance: Map<Char, Int> = ('0'..'9').associateWith { 1151 } +
      mapOf('-' to 586, ':' to 496, 'H' to 1461, 'L' to 1103, ' ' to 508, '·' to 535, '°' to 774)
  /** Colour emoji are drawn a little wider than their size. */
  private val emojiEm = 1.3f
  private val lineHeightEm = 1.172f

  private fun width(text: String, sp: Float): Float {
    val emoji = text.takeWhile { it !in advance }
    return ((if (emoji.isEmpty()) 0f else emojiEm) + text.drop(emoji.length).sumOf { advance.getValue(it) } / 2048f) * sp
  }

  private data class Screen(val name: String, val w: Int, val h: Int, val density: Float) {
    val cls = if (name == "television") LayoutClass.LARGE else LayoutClass.of(w, h)
  }

  /** In dp. */
  private val screens = listOf(
      Screen("Portal+", 1920, 1280, 1.125f), Screen("Portal+ upright", 1280, 1920, 1.125f),
      Screen("Portal+ 1219", 1829, 1219, 1.18125f), Screen("Mini turned", 1280, 800, 1f), Screen("Mini upright", 800, 1280, 1f),
      Screen("Mini 740 turned", 1184, 740, 1.08125f), Screen("Mini 740 upright", 740, 1184, 1.08125f),
      Screen("television", 960, 540, 2f))

  /** Every face at every size it comes in, as if each showed the weather; only one does today. */
  private val scales = FaceCatalog.entries.flatMap { it.sizes.ifEmpty { listOf(if (it.id == "minimal") 90 else 100) } }

  private val weathers = listOf(true, false).flatMap { fahrenheit ->
    (if (fahrenheit) listOf(-104, -9, 0, 72, 100, 118) else listOf(-76, -40, -5, 0, 22, 48)).map { temp ->
      Weather.Today(temp, 73, temp + 12, temp - 14, Long.MAX_VALUE)
    }
  }

  private class Line(val now: Float, val range: Float, val gap: Float, val sp: Float) { val total = now + gap + range }

  private fun line(screen: Screen, scale: Int, today: Weather.Today): Line {
    val sp = LargeWeather.textSp(minOf(screen.w, screen.h).toFloat(), scale)
    val now = width(LargeWeather.now(today), sp)
    val range = width(LargeWeather.range(today, 0)!!, sp * LargeWeather.RANGE_SHARE)
    val gap = LargeWeather.GAP_DP.toFloat()
    val share = LargeWeather.fit(now, range, gap, available(screen))
    return Line(now * share, range * share, gap, sp * share)
  }

  private fun available(s: Screen) =
      LargeWeather.availablePx(s.cls, (s.w * s.density).toInt(), s.density) / s.density

  private fun clockWidth(s: Screen, is24h: Boolean, scale: Int): Float {
    val spec = ClockSpec(font = Face.FONT_SANS_LIGHT, format = if (is24h) "24h" else "12h", sizeScale = scale)
    val label = DigitalClockTimeFormat.reservedLabels(spec, Locale.US).maxOf { width(it, 1f) }
    return DigitalClockGeometry.measure(1f, scale, label, lineHeightEm, s.w - 80, s.h, 2f).width.toFloat()
  }

  @Test fun theWholeLineFitsOnEveryScreenForEveryFaceAndTemperature() {
    var checked = 0
    for (s in screens) for (scale in scales) for (today in weathers) {
      val at = "${s.name} face $scale ${LargeWeather.now(today)} ${LargeWeather.range(today, 0)}"
      val line = line(s, scale, today)
      assertTrue("$at: ${line.total} of ${available(s)}", line.total <= available(s) + .01f)
      assertTrue("$at is still larger than the small weather: ${line.sp}", line.sp > 22f || scale > 100)
      checked++
    }
    assertEquals(screens.size * scales.size * weathers.size, checked)
  }

  @Test fun everydayTemperaturesKeepTheirFullSizeOnPortals() {
    for (s in screens.filter { it.name != "television" }) for (today in weathers.filter { it.temp in -9..99 })
      assertEquals(s.name, LargeWeather.textSp(minOf(s.w, s.h).toFloat()), line(s, 100, today).sp, .01f)
  }

  @Test fun roundingEachTextUpNeverPushesTheLowOut() {
    for (s in screens) for (scale in scales) for (today in weathers) {
      val d = s.density
      val sp = LargeWeather.textSp(minOf(s.w, s.h).toFloat(), scale)
      val now = width(LargeWeather.now(today), sp) * d
      val range = width(LargeWeather.range(today, 0)!!, sp * LargeWeather.RANGE_SHARE) * d
      val gap = (LargeWeather.GAP_DP * d).toInt().toFloat()
      val available = LargeWeather.availablePx(s.cls, (s.w * d).toInt(), d)
      val share = LargeWeather.fit(now, range, gap, available)
      val drawn = kotlin.math.ceil(now * share) + kotlin.math.ceil(range * share) + gap
      assertTrue("${s.name} face $scale ${LargeWeather.now(today)}: $drawn of $available", drawn <= available + .01f)
    }
    assertEquals("exactly 2 px are kept", 98f / 200f, LargeWeather.fit(100f, 100f, 0f, 100f), .0001f)
  }

  /** The bug: the line was given the clock's width, and nearly always needs more. */
  @Test fun theLineIsWiderThanTheClockSoItBringsItsOwnWidth() {
    for (is24h in listOf(false, true)) for (s in screens) {
      val today = Weather.Today(72, 2, 78, 60, Long.MAX_VALUE)
      assertTrue(s.name, line(s, 100, today).total > clockWidth(s, is24h, 100))
    }
    assertEquals(LinearLayout.LayoutParams.WRAP_CONTENT to 0, clusterLine(own = true, centred = false))
    assertEquals("the small weather's line too, centred under a wider clock",
        LinearLayout.LayoutParams.WRAP_CONTENT to Gravity.CENTER_HORIZONTAL, clusterLine(own = true, centred = true))
    assertEquals(LinearLayout.LayoutParams.MATCH_PARENT, clusterLine(own = false, centred = true).first)
  }

  @Test fun itMeetsNeitherTheCaptionNorTheNowPlayingCard() {
    for (s in screens.filter { it.name != "television" }) for (today in weathers) {
      val grid = ScreensaverLayout.grid(s.cls)
      val side = grid?.sideDp ?: 40
      val right = side + maxOf(line(s, 100, today).total, clockWidth(s, true, 100))
      // Upright on the Mini the card is at the top, and the caption has this corner to itself.
      val neighbour = if (grid?.topStack == true) grid.captionMaxFraction * s.w else LargeWeather.NOW_PLAYING_DP
      assertTrue("${s.name}: $right", right < s.w - side - neighbour)
    }
  }

  @Test fun theTallerCornerStaysBelowAFullCalendarOnTheMini() {
    for (s in screens.filter { it.cls.compact }) {
      val grid = ScreensaverLayout.grid(s.cls)!!
      val k = PhotoFrameCalendarPanel.scaleFor(2)
      fun text(sp: Float) = sp * k * lineHeightEm
      val rows = grid.calendarRows
      val card = text(15f) + 10 + rows * (6 + text(17f)) + rows * (12 + text(13f)) + 6 + text(15f) + 36 * k
      // Upright: under a timer and a now-playing card showing its controls.
      val above = if (grid.topStack) 51 + 14 + 40 + 131 + 102 + 14 else 0
      val sp = LargeWeather.textSp(minOf(s.w, s.h).toFloat())
      val corner = 85 * lineHeightEm + 4 + 22 * lineHeightEm + sp * lineHeightEm
      assertTrue(s.name, grid.topDp + above + card < s.h - grid.bottomDp - corner)
    }
  }

  /** Its width and gravity. */
  private fun clusterLine(own: Boolean, centred: Boolean): Pair<Int, Int> {
    val context = Mockito.mock(Context::class.java)
    var width = 0
    var gravity = 0
    Mockito.mockStatic(Looper::class.java).use { loops ->
      loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(Mockito.mock(Looper::class.java))
      Mockito.mockConstruction(Handler::class.java).use {
        Mockito.mockConstruction(LinearLayout.LayoutParams::class.java) { _, made -> width = made.arguments()[0] as Int }.use {
          val renderer = FaceRenderer(context)
          try {
            val made = renderer.javaClass
                .getDeclaredMethod("clusterLine", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(renderer, own, centred) as LinearLayout.LayoutParams
            gravity = made.gravity
          } finally { renderer.stop() }
        }
      }
    }
    return width to gravity
  }
}
