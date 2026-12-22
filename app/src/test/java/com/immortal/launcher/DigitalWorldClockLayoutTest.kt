/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Digital world clock's layout. Bodies are the card minus its padding and heading on a Portal+:
 * one slot 396x286, wide 876x286, tall 396x710, large 876x710.
 */
class DigitalWorldClockLayoutTest {
  private fun of(w: Float, h: Float, total: Int, font: Float = 1f) = DigitalWorldClockLayout.of(w, h, total, font)

  @Test fun oneSlotShowsFourClocksTwoByTwo() {
    val l = of(396f, 286f, 4)
    assertEquals(listOf(2, 2, 4), listOf(l.columns, l.rows, l.shown))
    assertTrue(l.scale >= 1f)
    assertTrue(l.showDay)
  }

  @Test fun eachBiggerSlotArrangesTheClocksForItsShape() {
    assertEquals(3 to 1, of(876f, 286f, 3).let { it.columns to it.rows })
    assertEquals(2 to 2, of(876f, 286f, 4).let { it.columns to it.rows })
    assertEquals(1 to 4, of(396f, 710f, 4).let { it.columns to it.rows })
    assertEquals(2 to 2, of(876f, 710f, 4).let { it.columns to it.rows })
  }

  @Test fun typeGrowsWithTheSlotAndWithFewerClocks() {
    val scales = listOf(of(396f, 286f, 4), of(396f, 710f, 4), of(876f, 710f, 4)).map { it.scale }
    assertEquals(scales.sorted(), scales)
    assertTrue(scales.last() > scales.first() * 2)
    assertTrue(of(396f, 286f, 1).scale > of(396f, 286f, 2).scale)
  }

  @Test fun everyCellHoldsItsWholeClock() {
    for (w in 200..1000 step 40) for (h in 120..800 step 40) for (n in 1..6) for (font in listOf(1f, 1.3f, 1.5f)) {
      val l = of(w.toFloat(), h.toFloat(), n, font)
      if (l.shown == 0) continue
      val gap = DigitalWorldClockLayout.GAP_DP
      val footer = if (l.shown < n) DigitalWorldClockLayout.footerHeight(font) else 0f
      val cellW = (w - gap * (l.columns - 1)) / l.columns
      val cellH = (h - footer - gap * (l.rows - 1)) / l.rows
      val need = (if (l.showDay) DigitalWorldClockLayout.FULL_HEIGHT else DigitalWorldClockLayout.COMPACT_HEIGHT) * font * l.scale
      assertTrue("$w x $h, $n clocks, font $font: $l", need <= cellH + .01f)
      assertTrue("$w x $h, $n clocks, font $font: $l", DigitalWorldClockLayout.WIDTH * font * l.scale <= cellW + .01f)
      assertTrue(l.columns * l.rows >= l.shown)
    }
  }

  @Test fun atMostFourAreShownAndTheRestAreCounted() {
    assertEquals(4, of(876f, 710f, 9).shown)
    // A small card with large text shows fewer; they are never squeezed in to fit.
    assertEquals(4, of(300f, 220f, 4).shown)
    assertEquals(1, of(300f, 200f, 4, font = 1.5f).shown)
  }

  @Test fun nothingToShowOrNoRoomIsEmpty() {
    assertEquals(0, of(396f, 286f, 0).shown)
    assertEquals(0, of(Float.NaN, 286f, 3).shown)
    assertEquals(0, of(396f, 0f, 3).shown)
    assertFalse(of(396f, Float.POSITIVE_INFINITY, 3).shown > 0)
  }

  // --- text ---

  private val summer = java.util.Date.from(java.time.Instant.parse("2026-07-01T21:05:00Z"))

  private fun zone(id: String) = java.util.TimeZone.getTimeZone(id)

  @Test fun theFaceFollowsTheTimeFormatAndTheZonesDaylightSaving() {
    val home = zone("America/Los_Angeles")
    val london = WorldClock("Europe/London", "Mum")
    assertEquals(DigitalClockFace("Mum", "22:05", "", "Today"),
        digitalClockFace(summer, london, zone("Europe/London"), home, use24 = true, java.util.Locale.US))
    assertEquals(DigitalClockFace("Mum", "10:05", "PM", "Today"),
        digitalClockFace(summer, london, zone("Europe/London"), home, use24 = false, java.util.Locale.US))
    val winter = java.util.Date.from(java.time.Instant.parse("2026-12-01T21:05:00Z"))
    assertEquals("21:05", digitalClockFace(winter, london, zone("Europe/London"), home, use24 = true, java.util.Locale.US).time)
    assertEquals("Tomorrow", digitalClockFace(winter, WorldClock("Asia/Tokyo"), zone("Asia/Tokyo"), home, true, java.util.Locale.US).day)
  }

  @Test fun anUnknownZoneClaimsNoTime() {
    val face = digitalClockFace(summer, WorldClock("Mars/Base"), null, zone("UTC"), use24 = false, java.util.Locale.US)
    assertEquals(DigitalClockFace("Base", "--:--", "", "Unknown zone"), face)
  }

  @Test fun theFaceIsReadOutAsOneSentence() =
      assertEquals("Mum, 10:05 PM, Tomorrow", DigitalClockFace("Mum", "10:05", "PM", "Tomorrow").spoken)
}
