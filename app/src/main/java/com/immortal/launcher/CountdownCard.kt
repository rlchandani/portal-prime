/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.TimeZone

/** One countdown as the Home card says it: "🎂 Birthday", "in 12 days". */
internal data class CountdownCardLine(val name: String, val phrase: String)

/** What the Countdown card on Home lists. Pure. */
internal object CountdownCard {
  /** Countdowns under the large one, when there is room. */
  const val MAX_NEXT = 2
  private const val DAY_MS = 86_400_000L

  /** The nearest countdown and the next [MAX_NEXT], as seen on [day]. A one-time date that is over is left out. */
  fun lines(events: List<CountdownConfig.Event>, day: WallClockDay): List<CountdownCardLine> {
    val today = calendar(day)
    return CountdownConfig.sorted(events, today).filter { it.daysUntil(today) >= 0 }.take(1 + MAX_NEXT)
        .map { CountdownCardLine(name(it), it.phrase(today)) }
  }

  private fun name(event: CountdownConfig.Event): String =
      "${event.emoji} ${event.label.ifBlank { "Event" }}".replace(Regex("\\s+"), " ").trim()

  /** The local date of [day], held in UTC, where every day has 24 hours. */
  private fun calendar(day: WallClockDay): Calendar =
      GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { time = Date(day.index * DAY_MS) }
}

/**
 * How the Countdown card fills the space under its heading: every size is multiplied by [scale] (the card's
 * [HomeWidgetScale], smaller only when even the nearest countdown would not fit), the name takes [nameLines] and
 * [next] more countdowns are listed. Pure; sizes are dp and sp at scale 1.
 */
internal data class CountdownCardLayout(val scale: Float, val phraseSp: Float, val nameLines: Int, val next: Int) {
  /** The height all of it takes at [fontScale]. */
  fun heightDp(fontScale: Float): Float = height(scale, fontScale, nameLines, next)

  companion object {
    const val NAME_SP = 28f
    const val NAME_LINE = 36f
    const val PHRASE_SP = 64f
    const val PHRASE_LINE = 70f
    const val PHRASE_GAP = 4f
    const val NEXT_SP = 24f
    const val NEXT_LINE = 32f
    /** Above the first of the next countdowns, and above each later one. */
    const val FIRST_GAP = 20f
    const val NEXT_GAP = 10f
    /** A glyph's average advance as a share of the font size, as in [HomeTodayLayout]. */
    private const val GLYPH_SHARE = 0.58f

    /**
     * For [widthDp] x [heightDp] under the heading. [phrase] is the nearest countdown's, always kept on one line;
     * [waiting] countdowns come after it. The next countdowns get room before the name's second line.
     */
    fun of(widthDp: Float, heightDp: Float, cardScale: Float, fontScale: Float, phrase: String, waiting: Int): CountdownCardLayout {
      val nearest = height(cardScale, fontScale, nameLines = 1, next = 0)
      val scale = if (nearest > heightDp) cardScale * (heightDp / nearest).coerceAtLeast(0f) else cardScale
      val next = (waiting.coerceIn(0, CountdownCard.MAX_NEXT) downTo 1)
          .firstOrNull { height(scale, fontScale, nameLines = 1, next = it) <= heightDp } ?: 0
      val nameLines = if (height(scale, fontScale, nameLines = 2, next = next) <= heightDp) 2 else 1
      val fits = widthDp / (phrase.length.coerceAtLeast(1) * GLYPH_SHARE * fontScale)
      return CountdownCardLayout(scale, minOf(PHRASE_SP * scale, fits), nameLines, next)
    }

    private fun height(scale: Float, fontScale: Float, nameLines: Int, next: Int): Float {
      val text = NAME_LINE * nameLines + PHRASE_LINE + NEXT_LINE * next
      val gaps = PHRASE_GAP + if (next > 0) FIRST_GAP + NEXT_GAP * (next - 1) else 0f
      return (text * fontScale + gaps) * scale
    }
  }
}
