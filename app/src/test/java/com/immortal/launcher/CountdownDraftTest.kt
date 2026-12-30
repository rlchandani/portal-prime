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
      val draft = CountdownDraft.of(saved)
      assertNull(saved.toString(), draft.error(saved))
      assertEquals(saved, draft.event(saved))
      assertEquals(saved, draft.event(saved, tidyName = false))
    }
  }

  @Test fun nameDateAndRepeatCanBeChangedAndTheIdStays() {
    val edited = CountdownDraft.of(birthday)
        .copy(name = " Grandpa ", month = "5", day = "6", yearly = false, year = "2027")
    assertEquals(CountdownConfig.Event(7L, "Grandpa", "🎂", 5, 6, 2027), edited.event(birthday))
    assertEquals(trip.copy(year = 0), CountdownDraft.of(trip).copy(yearly = true).event(trip))
  }

  @Test fun aYearlyCountdownMadeOneOffOffersItsNextOccurrence() {
    fun once(month: Int, day: Int) = CountdownDraft.of(birthday)
        .copy(month = month.toString(), day = day.toString()).repeating(false, today).year
    assertEquals(birthday.copy(year = 2027), CountdownDraft.of(birthday).repeating(false, today).event(birthday))
    assertEquals("today still counts", "2026", once(12, 29))
    assertEquals("2026", once(12, 31))
    assertEquals("2027", once(12, 28))
    assertEquals("the next leap year", "2028", once(2, 29))
    assertEquals("a date that never comes keeps this year", "2026", once(2, 30))
    assertEquals("2027", CountdownDraft.blank(today).copy(month = "3", day = "4").repeating(false, today).year)
    assertEquals("2026", CountdownDraft.blank(today).copy(month = "").repeating(false, today).year)
  }

  @Test fun february29AfterItsDayInALeapYearWaitsForTheNextOne() {
    val leap = CountdownDraft.of(birthday.copy(month = 2, day = 29))
    assertEquals("2028", leap.repeating(false, GregorianCalendar(2028, Calendar.FEBRUARY, 29)).year)
    assertEquals("2032", leap.repeating(false, GregorianCalendar(2028, Calendar.MARCH, 1)).year)
  }

  @Test fun aYearStillAheadSurvivesSwitchingRepeatOnAndOff() {
    val later = trip.copy(year = 2030)
    val draft = CountdownDraft.of(later)
    assertEquals(draft, draft.repeating(true, today).repeating(false, today))
    val past = CountdownDraft.of(trip.copy(year = 2020))
    assertEquals("2020", past.year)
    assertEquals("2027", past.repeating(true, today).repeating(false, today).year)
  }

  @Test fun editingTheDateOfAOneTimeCountdownMovesItToItsNextTime() {
    val once = CountdownDraft.of(birthday).copy(month = "12", day = "31").repeating(false, today)
    assertEquals("2026", once.year)
    assertEquals("31 March 2026 is over", "2027", once.dated(month = "3", today = today).year)
    assertEquals("today still counts", "2026", once.dated(day = "29", today = today).year)
    assertEquals("2027", once.dated(day = "28", today = today).year)
    val past = CountdownDraft.of(trip.copy(year = 2020))
    assertEquals(trip.copy(day = 21, year = 2027), past.dated(day = "21", today = today).event(trip.copy(year = 2020)))
    assertEquals("the next leap year", "2028", past.dated(month = "2", day = "29", today = today).year)
  }

  @Test fun aSavedPastDateStaysUntilItsMonthOrDayIsEdited() {
    val saved = trip.copy(year = 2020)
    val draft = CountdownDraft.of(saved)
    assertEquals(draft, draft.dated(month = "6", day = "20", today = today))
    assertEquals(saved.copy(label = "Old trip"), draft.copy(name = "Old trip").event(saved))
  }

  @Test fun aChosenYearSurvivesTheDatesPassedOnTheWay() {
    // The month goes 3, 2, 1 with the minus button; 29 February is not in 2027, 31 February in no year.
    val march29 = CountdownDraft.of(trip.copy(month = 3, day = 29))
    val february = march29.dated(month = "2", today = today)
    assertEquals("2028", february.year)
    assertEquals("2027", february.dated(month = "1", today = today).year)
    val march31 = CountdownDraft.of(trip.copy(month = 3, day = 31, year = 2030))
    assertEquals("2030", march31.dated(month = "2", today = today).year)
    assertEquals("2030", march31.dated(month = "2", today = today).dated(month = "1", today = today).year)
    // Typed: "1", then "12". An empty field changes nothing yet.
    val typed = CountdownDraft.of(birthday).copy(day = "31").repeating(false, today)
        .dated(month = "", today = today).dated(month = "1", today = today)
    assertEquals("2027", typed.year)
    assertEquals("2026", typed.dated(month = "12", today = today).year)
  }

  @Test fun aYearTypedByHandIsKeptWhileItIsAhead() {
    val typed = CountdownDraft.of(trip).withYear("2031")
    assertEquals("2031", typed.year)
    assertEquals("2031", typed.dated(month = "7", today = today).year)
    assertEquals("2020", typed.withYear("2020").year)
    assertEquals("2027", typed.withYear("2020").dated(month = "7", today = today).year)
    assertEquals(typed, CountdownDraft.ofParts(typed.parts()))
  }

  @Test fun aDateThatIsOverOffersItsNextTime() {
    val past = CountdownDraft.of(trip.copy(year = 2020))
    assertEquals(trip.copy(year = 2027), past.nextIfOver(today)?.event(trip.copy(year = 2020)))
    assertEquals("Use 20 June 2027", past.nextIfOver(today)?.let { CountdownText.use(it, java.util.Locale.ENGLISH) })
    assertEquals("the next leap year", "2028",
        CountdownDraft.of(trip.copy(month = 2, day = 29, year = 2024)).nextIfOver(today)?.year)
    assertNull("still ahead", CountdownDraft.of(trip).nextIfOver(today))
    assertNull("today", CountdownDraft.of(trip.copy(month = 12, day = 29, year = 2026)).nextIfOver(today))
    assertNull("yearly", past.repeating(true, today).nextIfOver(today))
    assertNull("half typed", past.withYear("202").nextIfOver(today))
    assertNull("no such date", past.copy(day = "31").nextIfOver(today))
    assertNull("accepted once", past.nextIfOver(today)?.nextIfOver(today))
  }

  @Test fun aYearlyCountdownGetsNoYearFromAnEditedDate() {
    assertEquals("", CountdownDraft.of(birthday).dated(month = "5", today = today).year)
  }

  @Test fun february29NeedsALeapYearOnlyWhenItHappensOnce() {
    val leap = CountdownDraft.of(birthday).copy(month = "2", day = "29")
    assertNull(leap.error(birthday))
    assertEquals("Choose a valid date for this month and year.", leap.copy(yearly = false, year = "2027").error(birthday))
    assertNull(leap.copy(yearly = false, year = "2028").error(birthday))
  }

  @Test fun aSavedDateThatDoesNotExistHasToBeCorrected() {
    val saved = trip.copy(month = 4, day = 31)
    val draft = CountdownDraft.of(saved)
    assertEquals("Choose a valid date for this month and year.", draft.error(saved))
    assertNull(draft.event(saved))
    assertEquals(saved.copy(day = 30), draft.copy(day = "30").event(saved))
    val broken = CountdownConfig.Event(9L, "Broken", "", 15, -2, -10)
    assertNotNull(CountdownDraft.of(broken).error(broken))
  }

  @Test fun anOldYearIsAcceptedOnlyWhileTheDateIsUntouched() {
    val old = trip.copy(year = 1999)
    assertEquals(old.copy(label = "Old trip"), CountdownDraft.of(old).copy(name = "Old trip").event(old))
    assertEquals("Enter a year from 2000 to 2100.", CountdownDraft.of(old).copy(day = "21").error(old))
  }

  @Test fun toolsLimitsANewNameAndSettingsDoesNot() {
    val long = CountdownDraft.blank(today).copy(name = "y".repeat(81))
    assertEquals("Use a name with 80 characters or fewer.", long.error())
    assertEquals("y".repeat(81), long.event(tidyName = false)?.label)
    assertEquals("Use a name with 80 characters or fewer.",
        CountdownDraft.of(birthday).copy(name = "y".repeat(81)).error(birthday))
    assertEquals("Enter a name.", CountdownDraft.of(birthday).copy(name = "  ").error(birthday, tidyName = false))
  }

  @Test fun incompleteNumbersAreADraftNotACountdown() {
    val draft = CountdownDraft.blank(today).copy(name = "Party")
    assertNull(draft.copy(month = "").event())
    assertNull(draft.copy(day = "0").event())
    assertNull(draft.copy(yearly = false, year = "20").event())
  }

  @Test fun theAddFormStartsWithTodayEveryYear() {
    assertEquals(CountdownDraft("", "🎂", "12", "29", "", true), CountdownDraft.blank(today))
  }

  @Test fun rotationKeepsTheDraftAndTheOpenedCountdown() {
    val draft = CountdownDraft.of(trip).copy(name = "", month = "", yearly = true)
    assertEquals(draft, CountdownDraft.ofParts(draft.parts()))
    listOf(null, birthday, trip, CountdownConfig.Event(Long.MIN_VALUE, "", "", 15, -2, -10)).forEach {
      assertEquals(it, countdownOfParts(countdownParts(it)))
    }
    assertNull(CountdownDraft.ofParts(listOf("a")))
    assertNull(countdownOfParts(listOf("x", "a", "b", "1", "1", "0")))
  }
}
