/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.zone.ZoneRules
import java.util.TimeZone

/** What one feed's TZID names mean on this Portal, whose own zone is [home]. */
internal class CalendarZones(lines: List<String>, private val home: TimeZone, private val times: ZoneTimes?,
    private val work: CalendarWork) {
  /** [rules] is set when [zone] alone would be wrong here: out of date on this device, or described by the feed. */
  class Zone(val zone: TimeZone, val rules: ZoneRules?)

  private val blocks by lazy { CalendarZoneBlock.all(lines, work) }
  private val calendarZone by lazy {
    lines.firstNotNullOfOrNull { line ->
      if (!line.startsWith("X-WR-TIMEZONE", ignoreCase = true)) null else CalendarProperty.parse(line)?.value?.trim()
    }
  }
  private val resolved = HashMap<String, Zone>()

  /**
   * In order: a name anyone knows (IANA's, else Windows' as Outlook and Exchange write it), the known name the feed's
   * own VTIMEZONE gives, the rules in that VTIMEZONE, and the feed's X-WR-TIMEZONE.
   *
   * When none of them helps, the event is read in the Portal's own zone. That is a guess, but a better one than the GMT
   * it used to be: a household puts its own calendars on its Portal, so an event's clock time is nearly always meant
   * for where the Portal is, and iCalendar reads a time with no zone at all the same way. GMT is right only for a
   * Portal that lives in it, and everywhere else shows a plausible time that is hours off.
   */
  fun of(tzid: String): Zone = resolved.getOrPut(tzid) {
    val name = tzid.trim()
    val block = blocks[name]
    named(name) ?: block?.location?.let(::named) ?: block?.rules(work)?.let { Zone(home, it) }
        ?: calendarZone?.let(::named) ?: Zone(home, null)
  }

  private fun named(name: String): Zone? =
      zone(name) ?: times?.windowsZone(name)?.let(::zone)
          ?: times?.rules(name)?.let { Zone(home, it) } // "UTC+05:30", which java.time reads and java.util doesn't.

  private fun zone(id: String): Zone? {
    val rules = times?.changedRules(id, own = home.id)
    // Android answers GMT for an id it doesn't know; only GMT's own names may mean that.
    val zone = TimeZone.getTimeZone(id).takeIf { it.id != "GMT" || GMT.matches(id) }
    return if (zone == null && rules == null) null else Zone(zone ?: home, rules)
  }

  private companion object {
    val GMT = Regex("GMT([+-]\\d.*|0)?")
  }
}
