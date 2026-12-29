/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import java.util.GregorianCalendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CountdownDraftTest {
  private val today = GregorianCalendar(2026, Calendar.DECEMBER, 29)
  private val birthday = CountdownConfig.Event(7L, "Grandma", "🎂", 3, 4, 0)
  private val trip = CountdownConfig.Event(8L, "Trip", "✈️", 6, 20, 2027)

  @Test fun openingAndSavingUntouchedGivesTheSameCountdown() {
    val odd = listOf(
        birthday, trip,
        birthday.copy(label = "  spaces  "),
        birthday.copy(label = "x".repeat(81)),
        birthday.copy(month = 2, day = 29),
        trip.copy(year = 1999), trip.copy(year = 2101), trip.copy(emoji = ""))
    odd.forEach { saved ->
      val draft = CountdownDraft.of(saved, today)
      assertNull(saved.toString(), draft.error(saved))
      assertEquals(saved, draft.event(saved))
      assertEquals(saved, draft.event(saved, tidyName = false))
    }
  }

  @Test fun nameDateAndRepeatCanBeChangedAndTheIdStays() {
    val edited = CountdownDraft.of(birthday, today)
        .copy(name = " Grandpa ", month = "5", day = "6", yearly = false, year = "2027")
    assertEquals(CountdownConfig.Event(7L, "Grandpa", "🎂", 5, 6, 2027), edited.event(birthday))
    assertEquals(trip.copy(year = 0), CountdownDraft.of(trip, today).copy(yearly = true).event(trip))
  }

  @Test fun aYearlyCountdownMadeOneOffStartsAtThisYear() {
    assertEquals(birthday.copy(year = 2026), CountdownDraft.of(birthday, today).copy(yearly = false).event(birthday))
  }

  @Test fun february29NeedsALeapYearOnlyWhenItHappensOnce() {
    val leap = CountdownDraft.of(birthday, today).copy(month = "2", day = "29")
    assertNull(leap.error(birthday))
    assertEquals("Choose a valid date for this month and year.", leap.copy(yearly = false, year = "2027").error(birthday))
    assertNull(leap.copy(yearly = false, year = "2028").error(birthday))
  }

  @Test fun aSavedDateThatDoesNotExistHasToBeCorrected() {
    val saved = trip.copy(month = 4, day = 31)
    val draft = CountdownDraft.of(saved, today)
    assertEquals("Choose a valid date for this month and year.", draft.error(saved))
    assertNull(draft.event(saved))
    assertEquals(saved.copy(day = 30), draft.copy(day = "30").event(saved))
    val broken = CountdownConfig.Event(9L, "Broken", "", 15, -2, -10)
    assertNotNull(CountdownDraft.of(broken, today).error(broken))
  }

  @Test fun anOldYearIsAcceptedOnlyWhileTheDateIsUntouched() {
    val old = trip.copy(year = 1999)
    assertEquals(old.copy(label = "Old trip"), CountdownDraft.of(old, today).copy(name = "Old trip").event(old))
    assertEquals("Enter a year from 2000 to 2100.", CountdownDraft.of(old, today).copy(day = "21").error(old))
  }

  @Test fun toolsLimitsANewNameAndSettingsDoesNot() {
    val long = CountdownDraft.blank(today).copy(name = "y".repeat(81))
    assertEquals("Use a name with 80 characters or fewer.", long.error())
    assertEquals("y".repeat(81), long.event(tidyName = false)?.label)
    assertEquals("Use a name with 80 characters or fewer.",
        CountdownDraft.of(birthday, today).copy(name = "y".repeat(81)).error(birthday))
    assertEquals("Enter a name.", CountdownDraft.of(birthday, today).copy(name = "  ").error(birthday, tidyName = false))
  }

  @Test fun incompleteNumbersAreADraftNotACountdown() {
    val draft = CountdownDraft.blank(today).copy(name = "Party")
    assertNull(draft.copy(month = "").event())
    assertNull(draft.copy(day = "0").event())
    assertNull(draft.copy(yearly = false, year = "20").event())
  }

  @Test fun theAddFormStartsWithTodayEveryYear() {
    assertEquals(CountdownDraft("", "🎂", "12", "29", "2026", true), CountdownDraft.blank(today))
  }

  @Test fun rotationKeepsTheDraftAndTheOpenedCountdown() {
    val draft = CountdownDraft.of(trip, today).copy(name = "", month = "", yearly = true)
    assertEquals(draft, CountdownDraft.ofParts(draft.parts()))
    listOf(null, birthday, trip, CountdownConfig.Event(Long.MIN_VALUE, "", "", 15, -2, -10)).forEach {
      assertEquals(it, countdownOfParts(countdownParts(it)))
    }
    assertNull(CountdownDraft.ofParts(listOf("a")))
    assertNull(countdownOfParts(listOf("x", "a", "b", "1", "1", "0")))
  }
}
