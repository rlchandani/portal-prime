/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** Whether the Question card's answer is open: only on the day it was opened, so midnight closes it. Pure. */
internal object QuestionCard {
  /** Short enough for the narrow column with enlarged text, where the full name is cut. */
  const val TITLE = "Daily question"
  const val HINT = "Tap for the answer"

  fun isOpen(openedOn: Long?, day: Long): Boolean = openedOn == day

  /** What a tap on [day] leaves: the day the answer was opened, or null when it is hidden. */
  fun tapped(openedOn: Long?, day: Long): Long? = if (isOpen(openedOn, day)) null else day

  /** What a screen reader says of the card, and what it says a tap does. */
  fun spokenState(open: Boolean): String = if (open) "Answer shown" else "Answer hidden"
  fun tapLabel(open: Boolean): String = if (open) "Hide the answer" else "Show the answer"
}

/**
 * How the Question card fills the space under its heading: every size is multiplied by [scale], the card's
 * [HomeWidgetScale] or less when the question with its answer would not fit. The answer's room is kept while it is
 * hidden, so a tap moves nothing. Pure; sizes are dp and sp at scale 1.
 */
internal data class QuestionCardLayout(val scale: Float, val questionLines: Int, val answerLines: Int) {
  /** The height all of it takes at [fontScale]. */
  fun heightDp(fontScale: Float): Float =
      ((QUESTION_LINE * questionLines + ANSWER_LINE * answerLines) * fontScale + GAP) * scale

  companion object {
    const val QUESTION_SP = 32f
    const val QUESTION_LINE = 40f
    const val ANSWER_SP = 40f
    const val ANSWER_LINE = 48f
    const val HINT_SP = 24f
    const val HINT_LINE = 32f
    const val GAP = 18f
    /** A glyph's average advance as a share of the font size, as in [HomeTodayLayout]. */
    const val GLYPH_SHARE = 0.58f
    private const val STEP = 0.95f
    private const val MIN_SCALE = 0.3f

    /** For [widthDp] x [heightDp] under the heading. */
    fun of(widthDp: Float, heightDp: Float, cardScale: Float, fontScale: Float, trivia: DailyContent.Trivia): QuestionCardLayout {
      var scale = cardScale
      while (true) {
        val question = lines(trivia.question, widthDp, QUESTION_SP * scale * fontScale)
        val answer = lines(trivia.answer, widthDp, ANSWER_SP * scale * fontScale)
        val layout = QuestionCardLayout(scale, question ?: 1, answer ?: 1)
        val fits = question != null && answer != null && layout.heightDp(fontScale) <= heightDp
        if (fits || scale * STEP < MIN_SCALE) return layout
        scale *= STEP
      }
    }

    /** Lines [text] takes when it wraps between words; null when a word is wider than the line. */
    fun lines(text: String, widthDp: Float, fontDp: Float): Int? {
      val room = (widthDp / (fontDp * GLYPH_SHARE)).toInt()
      var lines = 1
      var used = 0
      for (word in text.split(' ')) {
        if (word.length > room) return null
        val with = if (used == 0) word.length else used + 1 + word.length
        if (with <= room) used = with else { lines++; used = word.length }
      }
      return lines
    }
  }
}
