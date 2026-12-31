/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The month a reminder's day is picked from. Today is Friday 15 January 2027. */
class ReminderMonthTest {
  private fun day(text: String): Long = LocalDate.parse(text).toEpochDay()
  private val today = day("2027-01-15")
  private fun page(month: String, chosen: Long? = null, now: Long = today, locale: Locale = Locale.UK) =
      ReminderMonth.of(YearMonth.parse(month), chosen, now, locale)
  private fun ReminderMonth.Page.cells() = weeks.flatten().filterNotNull()

  @Test fun everyDayStandsOnceUnderItsOwnWeekday() {
    for (locale in listOf(Locale.UK, Locale.US)) for (month in listOf("2027-01", "2027-02", "2027-08", "2028-02", "2028-12")) {
      val page = page(month, locale = locale)
      val name = java.time.format.DateTimeFormatter.ofPattern("EEE", locale)
      assertEquals((1..YearMonth.parse(month).lengthOfMonth()).map { "$it" }, page.cells().map { it.number })
      assertEquals("the arrows never move", ReminderMonth.ROWS, page.weeks.size)
      page.weeks.forEach { week ->
        assertEquals(7, week.size)
        week.forEachIndexed { i, cell ->
          if (cell != null) assertEquals(page.weekdays[i], name.format(LocalDate.ofEpochDay(cell.day)))
        }
      }
    }
  }

  @Test fun weeksBeginAsTheCalendarsDo() {
    val monday = LocalDate.parse("2027-01-04")
    val sunday = LocalDate.parse("2027-01-03")
    fun begins(locale: Locale) = LocalDate.ofEpochDay(page("2027-01", locale = locale).weeks[1].first()!!.day)
    assertEquals(monday, begins(Locale.UK))
    assertEquals(sunday, begins(Locale.US))
  }

  @Test fun pastDaysCannotBePicked() {
    val page = page("2027-01")
    assertEquals((15..31).map { "$it" }, page.cells().filter { it.open }.map { it.number })
    assertEquals(listOf("15"), page.cells().filter { it.today }.map { it.number })
    assertFalse(page.earlier)
    assertTrue(page.later)
    assertTrue(page("2027-02").earlier)
  }

  @Test fun itEndsTwoYearsOn() {
    val page = page("2029-01")
    assertEquals((1..15).map { "$it" }, page.cells().filter { it.open }.map { it.number })
    assertFalse(page.later)
    assertTrue(page("2028-12").later)
    assertEquals(day("2030-02-28"), ReminderMonth.lastDay(day("2028-02-29")))
  }

  @Test fun leapYearsHaveTheirDay() {
    assertEquals("29", page("2028-02").cells().last().number)
    assertEquals("28", page("2027-02").cells().last().number)
  }

  @Test fun itBeginsWithTheChosenDaysMonth() {
    assertEquals(YearMonth.of(2027, 1), ReminderMonth.first(null, today))
    assertEquals(YearMonth.of(2028, 2), ReminderMonth.first(day("2028-02-29"), today))
    assertEquals("overdue", YearMonth.of(2027, 1), ReminderMonth.first(day("2026-11-02"), today))
    assertEquals("too far", YearMonth.of(2027, 1), ReminderMonth.first(day("2031-11-02"), today))
    assertEquals(listOf("20"), page("2027-02", chosen = day("2027-02-20")).cells().filter { it.chosen }.map { it.number })
  }

  @Test fun todayMovesAtMidnightAlsoIntoTheNextMonth() {
    val page = page("2027-01", now = today + 1)
    assertEquals("16", page.cells().first { it.open }.number)
    assertEquals("16", page.cells().single { it.today }.number)
    val over = page("2027-01", now = day("2027-02-01"))
    assertTrue(over.cells().none { it.open })
    assertFalse(over.earlier)
    assertTrue(over.later)
  }

  @Test fun eachDayIsReadOutInFull() {
    val cells = page("2027-01").cells()
    assertEquals("Today, Friday, January 15, 2027", cells[14].spoken)
    assertEquals("Saturday, January 16, 2027", cells[15].spoken)
    assertEquals("January 2027", page("2027-01").title)
  }
}
