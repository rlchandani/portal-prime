/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.DigitalClockFaceSpec.Face
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks in the always-on digital-clock screensaver's formatter rule: the output is byte-for-byte what a fresh
 * [SimpleDateFormat] would produce (so caching changed nothing visible), and the formatters are REUSED across ticks
 * with the same key — the direct proof the per-second allocation that drained an always-on panel is gone.
 */
class DigitalDreamClockTest {
  private val en = Locale.US
  private fun clock(face: Face, showSeconds: Boolean = false, showDate: Boolean = false) =
      DigitalDreamClock(face, showSeconds, showDate, bestDatePattern = { "d MMMM" })

  @Test
  fun timePatternMatchesTheFaceRules() {
    // FLIP/LED are always zero-padded hours and never show seconds.
    assertEquals("HH:mm", clock(Face.FLIP, showSeconds = true).timePattern(use24 = true))
    assertEquals("hh:mm", clock(Face.LED, showSeconds = true).timePattern(use24 = false))
    // Seconds only on non-analog faces that ask for them.
    assertEquals("H:mm:ss", clock(Face.CLASSIC, showSeconds = true).timePattern(use24 = true))
    assertEquals("h:mm:ss", clock(Face.NEON, showSeconds = true).timePattern(use24 = false))
    assertEquals("H:mm", clock(Face.ANALOG, showSeconds = true).timePattern(use24 = true)) // analog ignores seconds
    assertEquals("h:mm", clock(Face.CLASSIC, showSeconds = false).timePattern(use24 = false))
  }

  @Test
  fun rendersExactlyLikeAFreshSimpleDateFormat() {
    val now = Date(1_700_000_000_000L) // fixed instant
    val c = clock(Face.CLASSIC, showSeconds = true, showDate = true)
    val r = c.render(now, use24 = true, locale = en)
    assertEquals(SimpleDateFormat("H:mm:ss", en).format(now), r.time)
    assertEquals(SimpleDateFormat("EEEE '·' d MMMM", en).format(now), r.date)
  }

  @Test
  fun dateIsEmptyWhenNoDateLineIsShown() {
    val r = clock(Face.CLASSIC, showDate = false).render(Date(0L), use24 = true, locale = en)
    assertTrue(r.date.isEmpty())
  }

  @Test
  fun reusesTheSameFormatterAcrossTicksWithTheSameKey() {
    val c = clock(Face.CLASSIC, showSeconds = true)
    val first = c.timeFormatterFor(use24 = true, locale = en)
    val second = c.timeFormatterFor(use24 = true, locale = en)
    assertSame("steady-state ticks must not allocate a new formatter", first, second)
  }

  @Test
  fun rebuildsTheFormatterWhenTheKeyChanges() {
    val c = clock(Face.CLASSIC, showSeconds = true)
    val h24 = c.timeFormatterFor(use24 = true, locale = en)
    val h12 = c.timeFormatterFor(use24 = false, locale = en)
    assertNotSame("a 12/24h change must rebuild the formatter", h24, h12)
  }
}
