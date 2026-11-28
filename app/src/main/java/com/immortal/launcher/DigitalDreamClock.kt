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

/**
 * Formatter cache + time/date rendering for the always-on digital-clock screensaver ([DigitalDreamFaceView]).
 *
 * The view's tick runs once a second whenever seconds are shown. The old `update()` allocated two fresh
 * [SimpleDateFormat]s and called `getBestDateTimePattern` on EVERY tick — a per-second allocation + Android binder
 * read on a 24/7 surface (the project's "no DateFormatter in hot paths" rule, broken on an always-on screen). This
 * holds the formatters and rebuilds them only when their key — `(use24, locale)` — actually changes, so steady-state
 * ticks do no allocation. The one Android-only dependency ([bestDatePattern]) is injected so the whole class is
 * pure-JVM unit-testable (the framework's `getBestDateTimePattern` throws "not mocked" in unit tests).
 *
 * All access is from the view's single render thread, which is the only safe home for a shared [SimpleDateFormat].
 */
internal class DigitalDreamClock(
    private val face: Face,
    private val showSeconds: Boolean,
    /** Whether a date line is drawn at all (the view's `showDate && layout != MINIMAL`). */
    private val showDate: Boolean,
    /** The locale's best "day month" skeleton — Android's `getBestDateTimePattern(locale, "dMMMM")` in production. */
    private val bestDatePattern: (Locale) -> String,
) {
  /** The rendered strings for one tick. [date] is empty when no date line is shown. */
  data class Rendered(val time: String, val date: String)

  private data class Key(val use24: Boolean, val locale: Locale)

  private var key: Key? = null
  private var timeFormat: SimpleDateFormat? = null
  private var dateFormat: SimpleDateFormat? = null

  /** The time pattern for this face/seconds/24h combination — the same rule the view drew before. */
  fun timePattern(use24: Boolean): String = when {
    face == Face.FLIP || face == Face.LED -> if (use24) "HH:mm" else "hh:mm"
    showSeconds && face != Face.ANALOG -> if (use24) "H:mm:ss" else "h:mm:ss"
    else -> if (use24) "H:mm" else "h:mm"
  }

  /** Rebuild the cached formatters only when the key changes; a no-op (no allocation) otherwise. */
  private fun ensure(use24: Boolean, locale: Locale) {
    val next = Key(use24, locale)
    if (key == next) return
    timeFormat = SimpleDateFormat(timePattern(use24), locale)
    dateFormat = if (showDate) SimpleDateFormat("EEEE '·' " + bestDatePattern(locale), locale) else null
    key = next
  }

  /** The time and date text for [now], reusing cached formatters whenever the key is unchanged. */
  fun render(now: Date, use24: Boolean, locale: Locale): Rendered {
    ensure(use24, locale)
    return Rendered(timeFormat!!.format(now), dateFormat?.format(now).orEmpty())
  }

  /** Test seam: the cached time formatter for a key, so a test can prove it is the SAME instance across ticks. */
  internal fun timeFormatterFor(use24: Boolean, locale: Locale): SimpleDateFormat {
    ensure(use24, locale)
    return timeFormat!!
  }
}
