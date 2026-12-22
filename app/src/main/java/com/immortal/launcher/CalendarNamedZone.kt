/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.zone.ZoneRules
import java.util.Locale
import java.util.TimeZone

/**
 * Calendar events in a zone whose rules this device doesn't have: changed since its own were made
 * ([ZoneTimes.changedRules]), or described by the feed itself ([CalendarZoneBlock]).
 * java.util.Calendar can't be given such rules, so the arithmetic is done on the wall-clock time there (held as if it
 * were UTC) and only the results become instants. Every other zone keeps [CalendarFeed]'s original path. Pure.
 */
internal object CalendarNamedZone {
  private const val DAY_MS = 86_400_000L
  private val UTC: TimeZone get() = TimeZone.getTimeZone("UTC")
  private val STAMP = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
  private val UTC_UNTIL = Regex("(^|;)(UNTIL=)(\\d{8}T\\d{6})Z(?=;|$)", RegexOption.IGNORE_CASE)

  /**
   * The instant of a wall-clock time. As java.util does it: a time that happens twice is the later one, and a time the
   * clocks skipped moves forward by the gap.
   */
  fun instant(rules: ZoneRules, wallMs: Long): Long {
    val wall = LocalDateTime.ofEpochSecond(Math.floorDiv(wallMs, 1000L), 0, ZoneOffset.UTC)
    val offset = rules.getValidOffsets(wall).lastOrNull() ?: rules.getTransition(wall).offsetBefore
    return wallMs - offset.totalSeconds * 1000L
  }

  fun wall(rules: ZoneRules, instantMs: Long): Long =
      instantMs + rules.getOffset(Instant.ofEpochMilli(instantMs)).totalSeconds * 1000L

  /** [CalendarFeed.expandRecurrence] by [rules]: each occurrence keeps its wall-clock time across a rule change. */
  fun expand(rules: ZoneRules, start: Long, rrule: String, exdates: List<Long>, horizonEnd: Long, notBefore: Long): List<Long> {
    val startWall = wall(rules, start)
    // A day's margin on both sides: offsets differ along the way, and the caller drops what lies outside.
    val walls = CalendarFeed.expandRecurrence(startWall, wallUntil(rules, rrule), emptyList(),
        wall(rules, horizonEnd) + DAY_MS, wall(rules, notBefore.coerceAtLeast(Long.MIN_VALUE / 2)) - DAY_MS, UTC)
    val excluded = exdates.toHashSet()
    return walls.map { if (it == startWall) start else instant(rules, it) }.filter { it <= horizonEnd && it !in excluded }
  }

  /** A UTC UNTIL as the wall-clock time there; an invalid one is left for the expansion to refuse as before. */
  private fun wallUntil(rules: ZoneRules, rrule: String): String = UTC_UNTIL.replace(rrule) { match ->
    val utc = runCatching { LocalDateTime.parse(match.groupValues[3], STAMP).toEpochSecond(ZoneOffset.UTC) }.getOrNull()
        ?: return@replace match.value
    val there = Math.floorDiv(wall(rules, utc * 1000L), 1000L)
    match.groupValues[1] + match.groupValues[2] + STAMP.format(LocalDateTime.ofEpochSecond(there, 0, ZoneOffset.UTC))
  }
}
