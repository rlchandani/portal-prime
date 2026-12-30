/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/**
 * The days of a monthly or yearly rule that names them: "the second Tuesday" (BYDAY), "the last day" (BYMONTHDAY),
 * "the last weekday" (BYDAY with BYSETPOS), "in November" (BYMONTH). Also a series that began on the 29th, 30th or 31st:
 * a month without that day is skipped, as RFC 5545 says. [of] is null for every other rule, which keeps
 * [CalendarFeed]'s original path. Pure.
 */
internal class CalendarRepeatDays private constructor(
    /** Where the rule's days are counted and the hour is kept. */
    val zone: TimeZone,
    private val yearly: Boolean,
    private val first: LocalDate,
    private val months: Set<Int>,
    private val monthDays: Set<Int>,
    private val weekdays: Set<Weekday>,
    private val positions: Set<Int>,
) {
  /** [nth] in its month or year, from the end when negative; 0 is every one. */
  private data class Weekday(val day: DayOfWeek, val nth: Int)

  /** What an expansion works within; [exdates] are left out but counted. */
  class Limits(
      val interval: Int,
      val count: Int?,
      val until: Long?,
      val exdates: Set<Long>,
      val horizonEnd: Long,
      val notBefore: Long?,
      val work: CalendarWork?,
  )

  /** Whether the series begins on one of its own days. */
  private fun fits(): Boolean = first in daysIn(0L)

  /** The rule's days in the [offset]th month (or year) after the one it began in, in order. */
  fun daysIn(offset: Long): List<LocalDate> {
    val days = if (yearly) daysOfYear(Math.toIntExact(first.year + offset)) else {
      val month = YearMonth.from(first).plusMonths(offset)
      if (months.isEmpty() || month.monthValue in months) daysOf(month) else emptyList()
    }
    if (positions.isEmpty()) return days
    return days.filterIndexed { index, _ -> index + 1 in positions || index - days.size in positions }
  }

  private fun daysOfYear(year: Int): List<LocalDate> =
      if (months.isEmpty()) matching(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
      else months.sorted().flatMap { daysOf(YearMonth.of(year, it)) }

  private fun daysOf(month: YearMonth): List<LocalDate> = matching(month.atDay(1), month.atEndOfMonth())

  /** The days from [from] to [to], the span in which a weekday's number counts. */
  private fun matching(from: LocalDate, to: LocalDate): List<LocalDate> =
      (0..ChronoUnit.DAYS.between(from, to)).map(from::plusDays).filter { isMonthDay(it) && isWeekday(it, from, to) }

  private fun isMonthDay(date: LocalDate): Boolean =
      monthDays.isEmpty() || date.dayOfMonth in monthDays || date.dayOfMonth - date.lengthOfMonth() - 1 in monthDays

  private fun isWeekday(date: LocalDate, from: LocalDate, to: LocalDate): Boolean {
    if (weekdays.isEmpty()) return true
    val fromStart = (ChronoUnit.DAYS.between(from, date) / 7).toInt() + 1
    val fromEnd = -(ChronoUnit.DAYS.between(date, to) / 7).toInt() - 1
    return listOf(0, fromStart, fromEnd).any { Weekday(date.dayOfWeek, it) in weekdays }
  }

  /**
   * The occurrences from [start] on, each at its hour in [zone]. The start itself is always the first one, also of a
   * rule that doesn't fit it. With a COUNT everything since the start is counted; without one the months before
   * [Limits.notBefore] are skipped.
   */
  fun expand(start: Long, limits: Limits): List<Long> {
    val last = minOf(limits.horizonEnd, limits.until ?: Long.MAX_VALUE)
    if (start > last || (limits.count != null && limits.count <= 0)) return emptyList()
    val out = ArrayList<Long>()
    fun keep(at: Long) {
      if ((limits.notBefore == null || at >= limits.notBefore) && at !in limits.exdates) out += at
    }
    keep(start)
    var counted = 1
    val hour = Hour(start, zone)
    val end = periodsTo(dateOf(last, zone))
    var offset = firstOffset(start, limits)
    while (offset <= end && out.size < MAX_KEPT) {
      if (limits.work?.spend(CalendarWork.Kind.REPEAT_STEPS, if (yearly) YEAR_STEPS else MONTH_STEPS) == false) break
      for (date in daysIn(offset)) {
        if (date <= first) continue
        if (limits.count != null && counted >= limits.count) return out
        val at = hour.on(date)
        if (at > last) return out
        counted++
        keep(at)
      }
      offset += limits.interval
    }
    return out
  }

  /** One period early: a zone's offset can put [Limits.notBefore] on the other side of a month's end. */
  private fun firstOffset(start: Long, limits: Limits): Long {
    val notBefore = limits.notBefore
    if (limits.count != null || notBefore == null || notBefore <= start) return 0L
    val before = (periodsTo(dateOf(notBefore, zone)) - 1).coerceAtLeast(0L)
    return before - before % limits.interval
  }

  private fun periodsTo(date: LocalDate): Long {
    val years = date.year.toLong() - first.year
    return if (yearly) years else years * 12 + date.monthValue - first.monthValue
  }

  /** The start's time of day; as java.util does it, an hour the clocks skip moves forward by the gap. */
  private class Hour(start: Long, zone: TimeZone) {
    private val calendar = GregorianCalendar(zone).apply { timeInMillis = start }
    private val hour = calendar.get(Calendar.HOUR_OF_DAY)
    private val minute = calendar.get(Calendar.MINUTE)
    private val second = calendar.get(Calendar.SECOND)
    private val millis = calendar.get(Calendar.MILLISECOND)

    fun on(date: LocalDate): Long {
      calendar.clear()
      calendar.set(date.year, date.monthValue - 1, date.dayOfMonth, hour, minute, second)
      return calendar.timeInMillis + millis
    }
  }

  companion object {
    /** Far more than a horizon holds; only a feed gone wild gets there. */
    private const val MAX_KEPT = 366
    /** Days looked at per period. */
    private const val MONTH_STEPS = 31
    private const val YEAR_STEPS = 366
    /** From this day on some months are too short. */
    private const val SHORTEST_MONTH = 28
    /** Parts that choose days in a way not read here. */
    private val UNREAD = listOf("BYWEEKNO", "BYYEARDAY", "RSCALE")
    private val DAYS = mapOf("MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY,
        "TH" to DayOfWeek.THURSDAY, "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY)

    /**
     * For a rule split into its [parts] that began at [start]; null when it isn't one of these, or can't be read.
     *
     * [portal] is given for a start written in UTC: some exporters do that and still mean local days, so 01:00Z on the
     * 14th repeats on "the 13th". A start that isn't one of its rule's days in UTC is tried there, and is null when it
     * fits neither.
     */
    fun of(parts: Map<String, String>, start: Long, zone: TimeZone, portal: TimeZone? = null): CalendarRepeatDays? {
      val days = read(parts, start, zone) ?: return null
      if (portal == null || days.fits()) return days
      return read(parts, start, portal)?.takeIf { it.fits() }
    }

    private fun read(parts: Map<String, String>, start: Long, zone: TimeZone): CalendarRepeatDays? {
      val freq = parts["FREQ"]?.uppercase(Locale.US)
      if (freq != "MONTHLY" && freq != "YEARLY" || UNREAD.any { it in parts }) return null
      val months = numbers(parts["BYMONTH"], 1..12) ?: return null
      val monthDays = numbers(parts["BYMONTHDAY"], 1..31, fromEnd = true) ?: return null
      val weekdays = weekdays(parts["BYDAY"]) ?: return null
      val positions = numbers(parts["BYSETPOS"], 1..366, fromEnd = true) ?: return null
      val yearly = freq == "YEARLY"
      val first = dateOf(start, zone)
      if (monthDays.isNotEmpty() || weekdays.isNotEmpty()) {
        return CalendarRepeatDays(zone, yearly, first, months, monthDays, weekdays, positions)
      }
      if (months.isEmpty() && first.dayOfMonth <= SHORTEST_MONTH) return null
      // Without a day of its own the rule repeats the day it began on. A position in a list of one says nothing more.
      val named = if (yearly && months.isEmpty()) setOf(first.monthValue) else months
      return CalendarRepeatDays(zone, yearly, first, named, setOf(first.dayOfMonth), emptySet(), emptySet())
    }

    private fun dateOf(at: Long, zone: TimeZone): LocalDate = GregorianCalendar(zone).run {
      timeInMillis = at
      LocalDate.of(get(Calendar.YEAR), get(Calendar.MONTH) + 1, get(Calendar.DAY_OF_MONTH))
    }

    /** Empty without the part; null when one of its numbers is outside [range] (or, [fromEnd], its negative). */
    private fun numbers(part: String?, range: IntRange, fromEnd: Boolean = false): Set<Int>? {
      if (part == null) return emptySet()
      return part.split(',').mapTo(HashSet()) { token ->
        token.trim().toIntOrNull()?.takeIf { it in range || (fromEnd && -it in range) } ?: return null
      }
    }

    private fun weekdays(part: String?): Set<Weekday>? {
      if (part == null) return emptySet()
      return part.split(',').mapTo(HashSet()) { token ->
        val text = token.trim().uppercase(Locale.US)
        val day = DAYS[text.takeLast(2)] ?: return null
        val number = text.dropLast(2)
        val nth = if (number.isEmpty()) 0 else number.toIntOrNull()?.takeIf { it in 1..53 || -it in 1..53 } ?: return null
        Weekday(day, nth)
      }
    }
  }
}
