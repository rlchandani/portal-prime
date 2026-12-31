/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Question of the day card asks, when its answer shows, and how both fit every slot. */
class QuestionCardTest {
  private val zone = "America/New_York"
  private fun day(time: LocalDateTime) =
      WallClockDay.of(time.atZone(ZoneId.of(zone)).toInstant().toEpochMilli(), TimeZone.getTimeZone(zone)).index
  private val lateEvening = day(LocalDateTime.of(2026, 12, 30, 23, 59))
  private val midnight = day(LocalDateTime.of(2026, 12, 31, 0, 0))

  @Test fun everyQuestionIsAskedOnceAndHasAnAnswer() {
    for (trivia in DailyContent.TRIVIA) {
      assertTrue(trivia.question, trivia.question.endsWith("?"))
      assertTrue(trivia.question, trivia.answer.isNotBlank())
      assertFalse("the question gives it away: ${trivia.question}", trivia.question.contains(trivia.answer, ignoreCase = true))
    }
    assertEquals(DailyContent.TRIVIA.size, DailyContent.TRIVIA.map { it.question }.toSet().size)
  }

  @Test fun theSameDayAsksTheSameQuestionAndMidnightTheNext() {
    val morning = day(LocalDateTime.of(2026, 12, 30, 0, 0))
    assertEquals(DailyContent.triviaOn(morning), DailyContent.triviaOn(lateEvening))
    assertNotEquals(DailyContent.triviaOn(lateEvening), DailyContent.triviaOn(midnight))
  }

  @Test fun aMonthOfDaysAsksThemAll() {
    val first = LocalDate.of(2026, 12, 30).toEpochDay()
    assertEquals(DailyContent.TRIVIA.toSet(), (first until first + DailyContent.TRIVIA.size).map(DailyContent::triviaOn).toSet())
  }

  @Test fun aTapShowsTheAnswerAndAnotherHidesIt() {
    assertFalse(QuestionCard.isOpen(null, lateEvening))
    val opened = QuestionCard.tapped(null, lateEvening)
    assertTrue(QuestionCard.isOpen(opened, lateEvening))
    assertNull(QuestionCard.tapped(opened, lateEvening))
  }

  @Test fun midnightHidesTheAnswerAndTheNextTapShowsTheNewOne() {
    val opened = QuestionCard.tapped(null, lateEvening)
    assertFalse(QuestionCard.isOpen(opened, midnight))
    assertTrue(QuestionCard.isOpen(QuestionCard.tapped(opened, midnight), midnight))
  }

  @Test fun linesBreakBetweenWords() {
    fun lines(text: String, room: Int) = QuestionCardLayout.lines(text, room * QuestionCardLayout.GLYPH_SHARE * 10f + .1f, 10f)
    assertEquals(1, lines("one two", 7))
    assertEquals(2, lines("one two", 6))
    assertEquals(3, lines("one two three", 5))
    assertNull("a word is never cut in two", lines("one three", 4))
  }

  // The standard card is 456 x 400 dp; 396 x 286 is left under its heading.
  @Test fun theStandardCardUsesTheFullSizes() {
    val layout = QuestionCardLayout.of(396f, 286f, 1f, 1f, DailyContent.Trivia("What is the capital of Japan?", "Tokyo"))
    assertEquals(QuestionCardLayout(1f, questionLines = 2, answerLines = 1), layout)
  }

  /** The heading is 24 sp beside a 27 dp icon and a 12 dp gap. Its glyphs average under half the font size. */
  @Test fun theHeadingFitsTheNarrowColumnWithEnlargedText() {
    val room = 322f - 60f - 27f - 12f
    assertTrue(QuestionCard.TITLE, QuestionCard.TITLE.length * .5f * 24f * 1.3f <= room)
  }

  @Test fun aScreenReaderHearsTheStateAndWhatATapDoes() {
    assertEquals("Answer hidden" to "Show the answer", QuestionCard.spokenState(false) to QuestionCard.tapLabel(false))
    assertEquals("Answer shown" to "Hide the answer", QuestionCard.spokenState(true) to QuestionCard.tapLabel(true))
  }

  /** Every slot, down to the turned small Portal's 322 dp column, with normal and enlarged text. */
  @Test fun everyQuestionFitsWithItsAnswerAndStaysReadable() {
    for ((width, height) in listOf(322f to 229f, 456f to 229f, 322f to 260f, 322f to 560f, 456f to 400f, 456f to 812f, 936f to 400f, 936f to 812f))
      for (font in listOf(1f, 1.15f, 1.3f)) for (trivia in DailyContent.TRIVIA) {
        val inner = width - 60f
        val under = height - 114f
        val layout = QuestionCardLayout.of(inner, under, HomeWidgetScale.of(width, height), font, trivia)
        val case = "$width x $height, text $font, ${trivia.question}: $layout"
        assertTrue(case, layout.heightDp(font) <= under)
        assertEquals(case, layout.questionLines, QuestionCardLayout.lines(trivia.question, inner, QuestionCardLayout.QUESTION_SP * layout.scale * font))
        assertEquals(case, layout.answerLines, QuestionCardLayout.lines(trivia.answer, inner, QuestionCardLayout.ANSWER_SP * layout.scale * font))
        assertEquals(case, 1, QuestionCardLayout.lines(QuestionCard.HINT, inner, QuestionCardLayout.HINT_SP * layout.scale * font))
        assertTrue(case, QuestionCardLayout.QUESTION_SP * layout.scale * font >= 18f)
      }
  }
}
