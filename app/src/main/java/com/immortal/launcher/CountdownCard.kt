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

/** The card's [lines], and how many countdowns come [beyond] them. */
internal data class CountdownsSaid(val lines: List<CountdownCardLine>, val beyond: Int) {
  /**
   * How many countdowns a card too low for all its [lines] leaves out when only [next] come under the large one, counting
   * the ones [beyond] too. 0 on a card that has all its lines.
   */
  fun leftOut(next: Int): Int = (lines.size - 1 - next).let { if (it > 0) it + beyond else 0 }
}

/** What the Countdown card on Home lists. Pure. */
internal object CountdownCard {
  /** Countdowns under the large one, when there is room. */
  const val MAX_NEXT = 2
  /** Further away than this, a countdown in sleeps keeps the usual words. */
  const val MAX_SLEEPS = 30
  private const val DAY_MS = 86_400_000L

  /**
   * The nearest countdown and the next [MAX_NEXT], as seen on [day]. A one-time date that is over is left out.
   * With [sleeps] ([CountdownSleepsConfig]) they are counted in sleeps.
   */
  fun lines(events: List<CountdownConfig.Event>, day: WallClockDay, sleeps: Boolean = false): List<CountdownCardLine> {
    val today = calendar(day)
    return coming(events, today).take(1 + MAX_NEXT)
        .mapIndexed { index, event ->
          val inSleeps = if (sleeps) sleepsPhrase(event.daysUntil(today), large = index == 0) else null
          CountdownCardLine(name(event), inSleeps ?: event.phrase(today))
        }
  }

  /** How many countdowns there are on [day] beyond the ones [lines] gives. */
  fun beyond(events: List<CountdownConfig.Event>, day: WallClockDay): Int =
      (coming(events, calendar(day)).size - 1 - MAX_NEXT).coerceAtLeast(0)

  private fun coming(events: List<CountdownConfig.Event>, today: Calendar): List<CountdownConfig.Event> =
      CountdownConfig.sorted(events, today).filter { it.daysUntil(today) >= 0 }

  /**
   * "Today", "1 sleep to go", "5 sleeps to go"; null when the usual words stay. The small lines, not [large], say only
   * "5 sleeps": they share their line with the name, which would have no room left on a narrow card.
   */
  private fun sleepsPhrase(days: Int, large: Boolean): String? = when (days) {
    0 -> "Today"
    in 1..MAX_SLEEPS -> (if (days == 1) "1 sleep" else "$days sleeps") + if (large) " to go" else ""
    else -> null
  }

  /** Whether a tap anywhere on the card opens the countdowns: once they are read, empty or not, but not in Customize. */
  fun opens(lines: List<CountdownCardLine>?, editing: Boolean): Boolean = lines != null && !editing

  /**
   * [event]'s name on a surface the household shares. One marked private ([WhosThereContent.isPrivate]) keeps only its
   * day, as a private appointment does; its emoji would say what it is about.
   */
  fun name(event: CountdownConfig.Event): String =
      if (WhosThereContent.isPrivate(event.label)) WhosThereContent.PRIVATE_LABEL
      else "${event.emoji} ${event.label.ifBlank { "Event" }}".replace(Regex("\\s+"), " ").trim()

  /** The local date of [day], held in UTC, where every day has 24 hours. */
  private fun calendar(day: WallClockDay): Calendar =
      GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { time = Date(day.index * DAY_MS) }
}

/**
 * What the empty card says above its "Add a countdown" button, from the room under its heading. The button always
 * stays whole: a low card gets a shorter sentence or none. Pure; sizes are the ones [ApprovedHomeWidgetMessage] and
 * [ApprovedHomePillButton] draw.
 */
internal object CountdownEmptyLayout {
  const val ADD = "Add a countdown"
  const val GAP_DP = 18f
  val SENTENCES = listOf("Birthdays, trips and other days to look forward to.", "Birthdays, trips and more.")
  private const val TEXT_SP = 22f
  private const val LINE_SP = 30f
  private const val BUTTON_MIN_DP = 52f
  private const val BUTTON_PADDING_DP = 20f
  private const val BUTTON_SIDES_DP = 44f
  private const val GLYPH_SHARE = 0.58f

  /** The longest sentence that fits above the button, or null for the button alone. */
  fun sentence(widthDp: Float, heightDp: Float, fontScale: Float): String? =
      SENTENCES.firstOrNull { needed(it, widthDp, fontScale) <= heightDp }

  /** The height of [sentence] (null for none) with the button under it. */
  fun needed(sentence: String?, widthDp: Float, fontScale: Float): Float {
    val button = maxOf(BUTTON_MIN_DP, lines(ADD, widthDp - BUTTON_SIDES_DP, fontScale) * LINE_SP * fontScale + BUTTON_PADDING_DP)
    return button + if (sentence == null) 0f else GAP_DP + lines(sentence, widthDp, fontScale) * LINE_SP * fontScale
  }

  /** Lines [text] takes when it wraps between its words. */
  private fun lines(text: String, widthDp: Float, fontScale: Float): Int {
    val perLine = widthDp / (TEXT_SP * GLYPH_SHARE * fontScale)
    var lines = 1
    var used = 0
    for (word in text.split(' ')) {
      val wanted = if (used == 0) word.length else used + 1 + word.length
      if (used > 0 && wanted > perLine) { lines++; used = word.length } else used = wanted
    }
    return lines
  }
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
    /** What [ImmortalWidgetShell] takes of a card: its padding on both sides, and also its heading from the height. */
    const val SHELL_WIDTH = 60f
    const val SHELL_HEIGHT = 114f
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
