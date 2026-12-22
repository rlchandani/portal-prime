/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.DataInputStream
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.ZoneOffset
import java.time.zone.ZoneOffsetTransition
import java.time.zone.ZoneOffsetTransitionRule
import java.time.zone.ZoneRules

/**
 * Reads one compiled IANA time zone (a TZif file, RFC 9636, version 2 or later) into [ZoneRules]. Pure. Anything it
 * does not fully understand throws, so a zone is never shown by half-read rules.
 */
internal object TzifRules {
  private const val MAGIC = 0x545A6966 // "TZif"
  private const val RESERVED_BYTES = 15
  private const val LEAP_BYTES_V1 = 8
  private const val TYPE_BYTES = 6
  /** Well above any real zone (the longest has about 240 changes and 20 types). */
  private const val MAX_TIMES = 2_000
  private const val MAX_TYPES = 256
  private const val MAX_FOOTER = 100
  /** One common and one leap year. */
  private val PROBE_YEARS = listOf(2037, 2040)
  private const val HOUR = 3_600
  private const val DAY_HOURS = 24
  private const val WEEK = 7
  /** POSIX: a zone with summer time but no stated offset for it is an hour ahead. */
  private const val DEFAULT_SAVING = 3_600

  private class Header(val isUt: Int, val isStd: Int, val leaps: Int, val times: Int, val types: Int, val chars: Int)
  private class LocalType(val offset: ZoneOffset, val summer: Boolean)

  fun parse(bytes: ByteArray): ZoneRules {
    val input = DataInputStream(bytes.inputStream())
    val old = header(input)
    // The 32-bit copy of the data that every file starts with; the 64-bit one follows it.
    val oldBytes = old.times * 5 + old.types * TYPE_BYTES + old.chars + old.leaps * LEAP_BYTES_V1 + old.isStd + old.isUt
    require(input.skipBytes(oldBytes) == oldBytes) { "truncated" }
    val h = header(input)
    require(h.leaps == 0) { "leap seconds are not civil time" }
    val times = LongArray(h.times) { input.readLong() }
    require((1 until times.size).all { times[it - 1] < times[it] }) { "changes out of order" }
    val typeOf = IntArray(h.times) { input.readUnsignedByte() }
    val types = List(h.types) {
      LocalType(ZoneOffset.ofTotalSeconds(input.readInt()), input.readUnsignedByte() != 0).also { input.readUnsignedByte() }
    }
    val rest = h.chars + h.isStd + h.isUt
    require(input.skipBytes(rest) == rest) { "truncated" }
    val footer = input.readBytes().toString(Charsets.US_ASCII)
    require(footer.length in 2..MAX_FOOTER && footer.first() == '\n' && footer.last() == '\n') { "no footer" }
    return rules(times, typeOf, types, lastRules(footer.trim()))
  }

  private fun header(input: DataInputStream): Header {
    require(input.readInt() == MAGIC) { "not a TZif file" }
    require(input.readUnsignedByte() >= '2'.code) { "no 64-bit data" }
    input.skipBytes(RESERVED_BYTES)
    val h = Header(input.readInt(), input.readInt(), input.readInt(), input.readInt(), input.readInt(), input.readInt())
    // Checked before anything is allocated or skipped by them: a damaged count could ask for gigabytes.
    require(h.times in 0..MAX_TIMES && h.types in 1..MAX_TYPES && h.chars in 0..MAX_TYPES * 4 && h.leaps in 0..MAX_TYPES &&
        h.isStd in 0..h.types && h.isUt in 0..h.types) { "impossible counts" }
    return h
  }

  private fun rules(times: LongArray, typeOf: IntArray, types: List<LocalType>, last: List<ZoneOffsetTransitionRule>): ZoneRules {
    val first = types.first()
    var wall = first.offset
    var standard = first.offset
    val wallChanges = ArrayList<ZoneOffsetTransition>()
    val standardChanges = ArrayList<ZoneOffsetTransition>()
    fun change(at: Long, from: ZoneOffset, to: ZoneOffset) =
        ZoneOffsetTransition.of(LocalDateTime.ofEpochSecond(at, 0, from), from, to)
    times.forEachIndexed { i, at ->
      val next = types[typeOf[i]]
      if (next.offset != wall) wallChanges += change(at, wall, next.offset)
      if (!next.summer && next.offset != standard) {
        standardChanges += change(at, standard, next.offset)
        standard = next.offset
      }
      wall = next.offset
    }
    // ZoneRules applies the yearly rules from its last listed change on. When the file's last entry left the wall clock
    // alone (Scoresbysund in March 2024: a new standard time, the same hour), list the first change after it as well.
    val end = times.lastOrNull()
    if (end != null && last.isNotEmpty() && (wallChanges.lastOrNull()?.toEpochSecond() ?: Long.MIN_VALUE) < end) {
      val year = LocalDateTime.ofEpochSecond(end, 0, wall).year
      wallChanges += (year..year + 1).flatMap { y -> last.map { it.createTransition(y) } }
          .filter { it.toEpochSecond() > end }.minBy { it.toEpochSecond() }
    }
    return ZoneRules.of(first.offset, first.offset, standardChanges, wallChanges, last)
  }

  /**
   * The yearly changes after the listed ones, from the footer's POSIX TZ text such as "EST5EDT,M3.2.0,M11.1.0"; empty
   * when the zone no longer changes ("<+03>-3").
   */
  private fun lastRules(tz: String): List<ZoneOffsetTransitionRule> {
    val match = requireNotNull(TZ.matchEntire(tz)) { "unknown footer $tz" }
    val (standardText, summerName, summerText, start, end) = match.destructured
    if (summerName.isEmpty()) return emptyList()
    val standard = -seconds(standardText)
    val summer = if (summerText.isEmpty()) standard + DEFAULT_SAVING else -seconds(summerText)
    fun offset(seconds: Int) = ZoneOffset.ofTotalSeconds(seconds)
    return listOf(yearly(start, offset(standard), offset(standard), offset(summer)),
        yearly(end, offset(standard), offset(summer), offset(standard))).sortedBy { it.month }
        // A date that some years don't have would only fail later, when a time in such a year is asked for.
        .onEach { rule -> PROBE_YEARS.forEach(rule::createTransition) }
  }

  /** "M10.5.0/3": month, week (5 = last), day (0 = Sunday), local time; the time may lie days before or after. */
  private fun yearly(text: String, standard: ZoneOffset, before: ZoneOffset, after: ZoneOffset): ZoneOffsetTransitionRule {
    val (month, week, day, time) = requireNotNull(YEARLY.matchEntire(text)) { "unknown rule $text" }.destructured
    val at = if (time.isEmpty()) 2 * HOUR else seconds(time)
    // Midnight at the end of the named day stays on it; anything later or earlier moves the day.
    val endOfDay = at == DAY_HOURS * HOUR
    val shift = if (endOfDay) 0 else Math.floorDiv(at, DAY_HOURS * HOUR)
    val name = DayOfWeek.SUNDAY.plus(day.toLong() + shift)
    // The first such day on or after a date, or (negative) on or before one counted from the month's end.
    val date = if (week.toInt() == 5) -1 + shift else 1 + WEEK * (week.toInt() - 1) + shift
    require(if (week.toInt() == 5) date < 0 else date > 0) { "rule $text leaves its month" }
    return ZoneOffsetTransitionRule.of(Month.of(month.toInt()), date, name,
        if (endOfDay) LocalTime.MIDNIGHT else LocalTime.ofSecondOfDay(Math.floorMod(at, DAY_HOURS * HOUR).toLong()),
        endOfDay, ZoneOffsetTransitionRule.TimeDefinition.WALL, standard, before, after)
  }

  /** "[+-]h[:mm[:ss]]" in seconds. */
  private fun seconds(text: String): Int {
    val parts = text.trimStart('+', '-').split(':').map { it.toInt() }
    val total = parts[0] * HOUR + parts.getOrElse(1) { 0 } * 60 + parts.getOrElse(2) { 0 }
    return if (text.startsWith('-')) -total else total
  }

  private const val NAME = "(?:<[^>]+>|[A-Za-z]+)"
  private const val TIME = "[+-]?\\d+(?::\\d+){0,2}"
  private val TZ = Regex("$NAME($TIME)(?:($NAME)($TIME)?,([^,]+),([^,]+))?")
  private val YEARLY = Regex("M(\\d+)\\.([1-5])\\.([0-6])(?:/($TIME))?")
}
