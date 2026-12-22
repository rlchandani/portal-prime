/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.zone.ZoneOffsetTransition
import java.time.zone.ZoneRules
import java.util.Locale

/**
 * One VTIMEZONE of a feed: a zone described by its own STANDARD and DAYLIGHT parts rather than by a name anyone knows
 * (Outlook's "Customized Time Zone"). Pure.
 */
internal class CalendarZoneBlock(val id: String, val location: String?, private val parts: List<Part>) {
  /** A STANDARD or DAYLIGHT part's properties; RDATE may repeat. */
  internal class Part(val standard: Boolean, val properties: List<CalendarProperty>) {
    fun value(name: String): String? = properties.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value?.trim()
  }

  /** From [at] on, clocks show [to]; before the very first change they showed [from]. */
  private class Onset(val at: Long, val from: ZoneOffset, val to: ZoneOffset, val standard: Boolean)

  /** The offsets the block describes, through [LAST_YEAR]; null when any of it can't be understood. */
  fun rules(): ZoneRules? = runCatching {
    // Two parts starting together (Exchange, for a place without summer time): the standard one counts.
    val onsets = parts.flatMap(::onsets).sortedWith(compareBy({ it.at }, { it.standard }))
    require(onsets.isNotEmpty()) { "no parts" }
    val first = onsets.first().from
    var wall = first
    val changes = ArrayList<ZoneOffsetTransition>()
    onsets.forEachIndexed { i, onset ->
      if (onset.to == wall || onsets.getOrNull(i + 1)?.at == onset.at) return@forEachIndexed
      changes += ZoneOffsetTransition.of(LocalDateTime.ofEpochSecond(onset.at, 0, wall), wall, onset.to)
      wall = onset.to
    }
    ZoneRules.of(first, first, emptyList(), changes, emptyList())
  }.getOrNull()

  private fun onsets(part: Part): List<Onset> {
    val to = offset(requireNotNull(part.value("TZOFFSETTO")))
    val from = part.value("TZOFFSETFROM")?.let(::offset) ?: to
    val start = time(requireNotNull(part.value("DTSTART")), LocalTime.MIDNIGHT)
    val repeats = part.value("RRULE")?.let { yearly(it, start, from) }.orEmpty()
    val dates = part.properties.filter { it.name.equals("RDATE", ignoreCase = true) }
        .flatMap { it.value.split(',') }.map { time(it.substringBefore('/').trim(), start.toLocalTime()) }
    val all = (listOf(start) + repeats + dates).distinct()
    require(all.size <= MAX_ONSETS) { "too many changes" }
    return all.map { Onset(it.toEpochSecond(from), from, to, part.standard) }
  }

  /** The changes of "FREQ=YEARLY;BYMONTH=3;BYDAY=2SU" and its relatives; anything else throws. */
  private fun yearly(text: String, start: LocalDateTime, from: ZoneOffset): List<LocalDateTime> {
    val rule = text.split(';').filter { it.isNotBlank() }.associate { it.substringBefore('=').uppercase(Locale.US) to it.substringAfter('=').uppercase(Locale.US) }
    require(rule["FREQ"] == "YEARLY" && RULE_PARTS.containsAll(rule.keys)) { "unknown rule $text" }
    val interval = rule["INTERVAL"]?.toInt() ?: 1
    val count = rule["COUNT"]?.toInt()
    require(interval in 1..MAX_ONSETS && (count == null || count > 0)) { "unknown rule $text" }
    require("BYDAY" !in rule || "BYMONTH" in rule) { "unknown rule $text" }
    val months = rule["BYMONTH"]?.split(',')?.map { it.toInt() } ?: listOf(start.monthValue)
    // Exchange starts in 1601. Without a COUNT to keep, skip what no event can need.
    val skipped = if (count != null || start.year >= FIRST_YEAR) 0 else (FIRST_YEAR - start.year) / interval
    val onsets = generateSequence(start.year + skipped * interval) { it + interval }.takeWhile { it <= LAST_YEAR }
        .flatMap { year -> months.sorted().flatMap { days(YearMonth.of(year, it), rule, start.dayOfMonth) } }
        .map { it.atTime(start.toLocalTime()) }.filter { it >= start }
    val until = rule["UNTIL"]
    return onsets.takeWhile { until == null || endsAfter(until, it, from) }.let { if (count == null) it else it.take(count) }.toList()
  }

  private fun days(month: YearMonth, rule: Map<String, String>, startDay: Int): List<java.time.LocalDate> {
    val dates = rule["BYMONTHDAY"]?.split(',')?.map { it.toInt() }?.map { if (it < 0) month.lengthOfMonth() + 1 + it else it }
    val weekdays = rule["BYDAY"]?.split(',')?.map { requireNotNull(WEEKDAY.matchEntire(it)) { "unknown day $it" }.destructured }
        ?: return (dates ?: listOf(startDay)).filter { it in 1..month.lengthOfMonth() }.sorted().map(month::atDay)
    return weekdays.flatMap { (nth, name) ->
      val matching = (1..month.lengthOfMonth()).map(month::atDay).filter { it.dayOfWeek == DAYS.getValue(name) }
      val n = nth.ifEmpty { null }?.toInt()
      if (n == null) matching else listOfNotNull(matching.getOrNull(if (n > 0) n - 1 else matching.size + n))
    }.filter { dates == null || it.dayOfMonth in dates }.sorted()
  }

  private fun endsAfter(until: String, onset: LocalDateTime, from: ZoneOffset): Boolean {
    val end = time(until, LocalTime.MAX)
    return if (until.endsWith('Z')) onset.toEpochSecond(from) <= end.toEpochSecond(ZoneOffset.UTC) else onset <= end
  }

  /** "20260308T020000", or a bare date at [timeOfDay]. */
  private fun time(text: String, timeOfDay: LocalTime): LocalDateTime =
      if ('T' in text) LocalDateTime.parse(text.removeSuffix("Z"), STAMP)
      else java.time.LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE).atTime(timeOfDay)

  /** "-0800", "+053000" or "+05:30". */
  private fun offset(text: String): ZoneOffset {
    val (sign, h, m, s) = requireNotNull(OFFSET.matchEntire(text)) { "unknown offset $text" }.destructured
    val seconds = h.toInt() * 3600 + m.toInt() * 60 + (s.ifEmpty { "0" }).toInt()
    return ZoneOffset.ofTotalSeconds(if (sign == "-") -seconds else seconds)
  }

  companion object {
    private const val FIRST_YEAR = 1969
    private const val LAST_YEAR = 2060
    private const val MAX_ONSETS = 2_000
    private val RULE_PARTS = setOf("FREQ", "INTERVAL", "BYMONTH", "BYDAY", "BYMONTHDAY", "UNTIL", "COUNT", "WKST")
    private val DAYS = mapOf("MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY,
        "TH" to DayOfWeek.THURSDAY, "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY)
    private val WEEKDAY = Regex("([+-]?[1-5])?(MO|TU|WE|TH|FR|SA|SU)")
    private val OFFSET = Regex("([+-])(\\d{2}):?(\\d{2}):?(\\d{2})?")
    private val STAMP = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)

    /** Every VTIMEZONE in an unfolded feed by its TZID; the first of a repeated one. */
    fun all(lines: List<String>): Map<String, CalendarZoneBlock> {
      val found = LinkedHashMap<String, CalendarZoneBlock>()
      var i = 0
      while (i < lines.size) {
        if (!lines[i].trim().equals("BEGIN:VTIMEZONE", ignoreCase = true)) { i++; continue }
        val end = (i + 1 until lines.size).firstOrNull { lines[it].trim().equals("END:VTIMEZONE", ignoreCase = true) } ?: break
        block(lines.subList(i + 1, end))?.let { found.putIfAbsent(it.id, it) }
        i = end + 1
      }
      return found
    }

    private fun block(body: List<String>): CalendarZoneBlock? {
      var id: String? = null
      var location: String? = null
      val parts = ArrayList<Part>()
      var open: MutableList<CalendarProperty>? = null
      for (line in body) {
        val p = CalendarProperty.parse(line.trim()) ?: continue
        when (p.name.uppercase(Locale.US)) {
          "BEGIN" -> open = ArrayList<CalendarProperty>().also { parts += Part(p.value.equals("STANDARD", ignoreCase = true), it) }
          "END" -> open = null
          "TZID" -> if (open == null) id = p.value.trim().trim('"')
          "X-LIC-LOCATION" -> if (open == null) location = p.value.trim()
          else -> open?.add(p)
        }
      }
      return id?.let { CalendarZoneBlock(it, location, parts) }
    }
  }
}
