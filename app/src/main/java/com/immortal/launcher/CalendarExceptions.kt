/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Single instances a repeating event leaves out. An exporter writes a moved or cancelled instance as its own VEVENT with
 * the series' UID and a RECURRENCE-ID naming the instance it stands in for; the series must not show that one as well.
 */
internal object CalendarExceptions {
  class Identity(val uid: String, val recurrenceId: CalendarProperty?) {
    val isException: Boolean get() = recurrenceId != null
  }

  /** Occurrences to leave out: [instants], and any on [days] (since 1970, in the event's own zone). */
  class Excluded(val instants: Set<Long>, val days: Set<Long>)

  /** The instances replaced in an unfolded feed, by UID. */
  fun replacedInstances(lines: List<String>, work: CalendarWork): Map<String, List<CalendarProperty>> {
    // Most feeds have none: don't read every event twice for nothing.
    if (lines.none { it.startsWith(RECURRENCE_ID, ignoreCase = true) }) return emptyMap()
    val found = HashMap<String, MutableList<CalendarProperty>>()
    var event = -1
    lines.forEachIndexed { i, line ->
      val text = line.trim()
      if (text.equals("BEGIN:VEVENT", ignoreCase = true)) event = i + 1
      else if (event >= 0 && text.equals("END:VEVENT", ignoreCase = true)) {
        identity(lines.subList(event, i))?.let { id -> id.recurrenceId?.takeIf { work.spend(CalendarWork.Kind.REPLACEMENTS) }?.let { found.getOrPut(id.uid) { ArrayList() } += it } }
        event = -1
      }
    }
    return found
  }

  /** Null without a UID. iCloud gives an event's alarms their own UID, so parts inside the event are skipped. */
  fun identity(body: List<String>): Identity? {
    var uid: String? = null
    var instance: CalendarProperty? = null
    var depth = 0
    for (line in body) when {
      line.startsWith("BEGIN:", ignoreCase = true) -> depth++
      line.startsWith("END:", ignoreCase = true) -> depth--
      depth > 0 -> Unit
      line.startsWith("UID", ignoreCase = true) -> CalendarProperty.parse(line)?.let { if (it.name.equals("UID", ignoreCase = true)) uid = it.value.trim() }
      line.startsWith(RECURRENCE_ID, ignoreCase = true) -> instance = CalendarProperty.parse(line)
    }
    return uid?.let { Identity(it, instance) }
  }

  /** "20261021T000000" as the date it names; a UTC time stays an instant unless it is midnight. */
  fun asDate(p: CalendarProperty): CalendarProperty {
    val value = p.value.trim()
    if (value.length <= DATE_LENGTH || (value.endsWith('Z') && !value.endsWith("T000000Z"))) return p
    return CalendarProperty(p.name, mapOf("VALUE" to "DATE"), value.take(DATE_LENGTH))
  }

  /** The day a bare date names, or null for a date with a time. */
  fun bareDay(p: CalendarProperty): Long? = p.value.trim().takeIf { it.length == DATE_LENGTH }
      ?.let { runCatching { LocalDate.parse(it, DAY).toEpochDay() }.getOrNull() }

  private const val RECURRENCE_ID = "RECURRENCE-ID"
  private const val DATE_LENGTH = 8
  private val DAY = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT)
}
