/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The line under the photo screen's clock is whole: it has the screen's room, not the clock's, and shrinks only then. */
class ClockMetaRowTest {
  private class Screen(val name: String, val widthDp: Int, val density: Float, val cls: LayoutClass)

  private val screens = listOf(
      Screen("Portal+", 1920, 1.125f, LayoutClass.LARGE), Screen("Portal+ upright", 1280, 1.125f, LayoutClass.LARGE),
      Screen("Mini turned", 1280, 1f, LayoutClass.COMPACT_LANDSCAPE), Screen("Mini upright", 800, 1f, LayoutClass.COMPACT_PORTRAIT))
  private val fontScales = listOf(1f, 1.15f, 1.3f)

  /** Generous Roboto advances, in em. */
  private fun em(c: Char): Float = when {
    c.isDigit() -> .562f
    c == ' ' -> .248f
    c == ',' || c == ':' -> .25f
    c == '%' -> .733f
    c == '°' || c == '•' -> .38f
    c in "WMm" -> .89f
    c.isUpperCase() -> .69f
    c.isLowerCase() -> .57f
    else -> 1.3f // an emoji
  }

  private fun width(text: String, px: Float): Float = text.sumOf { em(it).toDouble() }.toFloat() * px

  private val row = listOf("Wed, Dec 30", "   •   ", "100% ⚡", "   •   ", "☁ 72°")

  private fun widths(s: Screen, fontScale: Float): List<Float> = row.map { width(it, 22f * fontScale * s.density) }

  /** "11:51" at the clock's normal size, in px. */
  private fun narrowClock(s: Screen): Int = width("11:51", 85f * s.density).toInt()

  private fun available(s: Screen, position: GridPosition, clockPx: Int = narrowClock(s)): Float =
      ClockMetaRow.availablePx(s.cls, position, (s.widthDp * s.density).toInt(), s.density, clockPx)

  /** At the bottom centre the corners on both sides limit it; see its own test. */
  private val roomy = GridPosition.entries - GridPosition.BOTTOM_CENTER

  @Test fun theWholeLineFitsOnEveryScreenAtEveryTextSizeWhereverTheClockIs() {
    for (s in screens) for (fontScale in fontScales) for (position in GridPosition.entries) {
      val at = "${s.name} x$fontScale $position"
      val widths = widths(s, fontScale)
      val room = available(s, position)
      val share = ClockMetaRow.share(widths, room)
      assertTrue(at, widths.sumOf { kotlin.math.ceil(it * share).toDouble() } <= room + .01)
      if (position in roomy) assertTrue("$at stays readable: $share", share * fontScale >= .99f)
      // The column's own cap on the small Portal.
      ScreensaverLayout.grid(s.cls)?.takeIf { position != GridPosition.MIDDLE_CENTER }?.let {
        assertTrue(at, room <= it.clockMaxFraction * s.widthDp * s.density + .01f)
      }
    }
  }

  @Test fun atTheNormalTextSizeNothingShrinksAlthoughTheLineIsWiderThanTheClock() {
    for (s in screens) {
      val widths = widths(s, 1f)
      assertTrue(s.name, widths.sum() > width("11:51", 85f * s.density))
      for (position in roomy) assertEquals("${s.name} $position", 1f, ClockMetaRow.share(widths, available(s, position)), 0f)
    }
  }

  @Test fun atTheBottomCentreItMeetsNeitherCorner() {
    val big = screens.first()
    assertEquals("40 dp, the 702 dp card and 16 dp on each side", (1920 - 2 * 758) * big.density,
        available(big, GridPosition.BOTTOM_CENTER), .1f)
    for (s in screens.drop(1)) assertEquals("${s.name}: no room beside it but the clock's own",
        narrowClock(s).toFloat(), available(s, GridPosition.BOTTOM_CENTER), 0f)
  }

  @Test fun aClockWiderThanThatRoomLendsTheLineItsWidth() {
    for (s in screens) for (position in GridPosition.entries) {
      val room = available(s, position)
      assertEquals("${s.name} $position", room + 50f, available(s, position, clockPx = room.toInt() + 50), 1f)
    }
  }

  @Test fun nothingToShowKeepsItsSize() = assertEquals(1f, ClockMetaRow.share(listOf(0f, 0f), 100f), 0f)

  @Test fun onlyADateAloneUnderALargeCentredClockStillWraps() {
    val bold = ClockSpec(font = ScreensaverFaceLayout.BOLD_FONT, sizeScale = 200, position = GridPosition.MIDDLE_CENTER)
    assertTrue(ClockMetaRow.wrapsUnderClock(LayoutClass.LARGE, bold, texts = 1))
    assertFalse("with the battery beside it", ClockMetaRow.wrapsUnderClock(LayoutClass.LARGE, bold, texts = 3))
    assertFalse(ClockMetaRow.wrapsUnderClock(LayoutClass.COMPACT_PORTRAIT, bold, texts = 1))
    assertFalse(ClockMetaRow.wrapsUnderClock(LayoutClass.LARGE, ClockSpec(position = GridPosition.BOTTOM_RIGHT), texts = 1))
  }

  @Test fun theRendererShrinksEveryVisibleTextTogetherAndOnlyWhenOneChanged() {
    val metrics = Mockito.mock(DisplayMetrics::class.java).apply { widthPixels = 800; density = 1f }
    val resources = Mockito.mock(Resources::class.java)
    Mockito.`when`(resources.displayMetrics).thenReturn(metrics)
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.resources).thenReturn(resources)
    val views = row.map { text ->
      Mockito.mock(TextView::class.java).also { view -> Mockito.`when`(view.text).thenReturn(text) }
    }
    Mockito.mockStatic(Looper::class.java).use { loops ->
      loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(Mockito.mock(Looper::class.java))
      Mockito.mockConstruction(Handler::class.java).use {
        Mockito.mockConstruction(TextPaint::class.java) { paint, _ ->
          var size = 0f
          Mockito.doAnswer { size = it.getArgument(0); null }.`when`(paint).setTextSize(Mockito.anyFloat())
          Mockito.`when`(paint.measureText(Mockito.anyString())).thenAnswer { width(it.getArgument(0), size) }
        }.use {
          val renderer = FaceRenderer(context)
          try {
            fun set(name: String, value: Any?) =
                renderer.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(renderer, value)
            val fit = renderer.javaClass.getDeclaredMethod("fitMetaRow").apply { isAccessible = true }
            val px = 22f * 1.3f
            set("face", Face("test", clock = ClockSpec(position = GridPosition.BOTTOM_LEFT)))
            set("gridClass", LayoutClass.COMPACT_PORTRAIT)
            set("metaRow", views.map { it to px })
            fit.invoke(renderer)
            val share = ClockMetaRow.share(row.map { width(it, px) },
                ClockMetaRow.availablePx(LayoutClass.COMPACT_PORTRAIT, GridPosition.BOTTOM_LEFT, 800, 1f, clockPx = 0))
            assertTrue("$share", share < 1f)
            views.forEach { Mockito.verify(it).setTextSize(TypedValue.COMPLEX_UNIT_PX, px * share) }
            fit.invoke(renderer)
            views.forEach { Mockito.verify(it, Mockito.times(1)).setTextSize(Mockito.anyInt(), Mockito.anyFloat()) }
            // No battery any more: its text and dot leave their room to the others.
            views.subList(1, 3).forEach { Mockito.`when`(it.visibility).thenReturn(View.GONE) }
            fit.invoke(renderer)
            listOf(views[0], views[3], views[4]).forEach { Mockito.verify(it).setTextSize(TypedValue.COMPLEX_UNIT_PX, px) }
            // The battery is back, under a clock that was laid out wider than the line.
            views.subList(1, 3).forEach { Mockito.`when`(it.visibility).thenReturn(View.VISIBLE) }
            val clockView = Mockito.mock(View::class.java)
            Mockito.`when`(clockView.measuredWidth).thenReturn(600)
            val clock = Mockito.mock(ClockFaceView::class.java)
            Mockito.`when`(clock.view).thenReturn(clockView)
            set("clockFace", clock)
            fit.invoke(renderer)
            views.subList(1, 3).forEach { Mockito.verify(it).setTextSize(TypedValue.COMPLEX_UNIT_PX, px) }
          } finally { renderer.stop() }
        }
      }
    }
  }
}
