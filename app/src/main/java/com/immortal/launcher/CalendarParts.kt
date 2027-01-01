/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Locale

/** Tells an event's own lines from those of the parts inside it: alarms, and whatever else an exporter puts there. */
internal object CalendarParts {
  /**
   * [unsure]: nobody knows which lines were the event's own, a "Private:" among them. It is shown without a name and a
   * place then.
   */
  class Own(val lines: List<String>, val unsure: Boolean)

  /**
   * Every event of an unfolded feed. One without an END stops where the next begins or the calendar ends.
   *
   * A stray "END:VEVENT" or "BEGIN:VEVENT" from a badly folded description cuts one event into two pieces that look
   * whole, with the name in one and the place in the other. So wherever two events don't follow each other cleanly, the
   * ones on both sides are unsure. Cleanly is: an END, then nothing but other whole parts, then the next BEGIN.
   */
  fun events(lines: List<String>): List<Own> {
    val found = ArrayList<Own>()
    val calendarEnd = lines.indexOfLast { ended(it).equals(CALENDAR, ignoreCase = true) }
    var pastes = true
    var unsureStart = false
    var i = 0
    while (i < lines.size) {
      if (!begun(lines[i]).equals(EVENT, ignoreCase = true)) { i++; continue }
      var end = i + 1
      while (end < lines.size) {
        // A whole calendar pasted into a description is one part of this event, with all the events in it.
        if (pastes && begun(lines[end]).equals(CALENDAR, ignoreCase = true)) {
          val pasteEnd = (end + 1 until calendarEnd).firstOrNull { ended(lines[it]).equals(CALENDAR, ignoreCase = true) }
          if (pasteEnd != null) { end = pasteEnd + 1; continue }
          pastes = false // Nor does any later one end: don't look again.
        }
        if (stopsEvent(lines[end])) break
        end++
      }
      val whole = end < lines.size && ended(lines[end]).equals(EVENT, ignoreCase = true)
      val gap = if (whole) gapFrom(lines, end + 1) else Gap(end, loose = true, looseAtEnd = true)
      found += own(lines.subList(i + 1, end), sure = !unsureStart && !gap.loose)
      unsureStart = gap.looseAtEnd
      i = gap.next
    }
    return found
  }

  /**
   * What stands between an event and the [next] one or the calendar's end. [loose]: lines that belong to no part, so the
   * event may have ended too early. [looseAtEnd]: also after the last END, so the next may have begun too early.
   *
   * A line of the calendar's own ("X-WR-CALNAME") is none of them: some programs write it after the events, and it holds
   * neither a name nor a place. After a stray END the event's true END still follows, and that is loose.
   */
  private class Gap(val next: Int, val loose: Boolean, val looseAtEnd: Boolean)

  private fun gapFrom(lines: List<String>, from: Int): Gap {
    var loose = false
    var looseAtEnd = false
    var part: String? = null
    var i = from
    while (i < lines.size && !endsGap(lines[i])) {
      val line = lines[i++]
      if (line.isBlank() || part == null && line.startsWith("X-", ignoreCase = true)) continue
      val ended = ended(line)
      if (part != null) {
        if (ended.equals(part, ignoreCase = true)) part = null
        continue
      }
      part = begun(line)?.takeIf { it.uppercase(Locale.US) in BESIDE_EVENTS || it.startsWith("X-", ignoreCase = true) }
      if (part == null) { loose = true; looseAtEnd = !ended.equals(EVENT, ignoreCase = true) }
    }
    return if (part == null) Gap(i, loose, looseAtEnd) else Gap(i, loose = true, looseAtEnd = true)
  }

  private fun endsGap(line: String): Boolean = ended(line).equals(CALENDAR, ignoreCase = true) ||
      begun(line).let { it.equals(EVENT, ignoreCase = true) || it.equals(CALENDAR, ignoreCase = true) }

  private fun stopsEvent(line: String): Boolean = begun(line).equals(EVENT, ignoreCase = true) ||
      ended(line).let { it.equals(EVENT, ignoreCase = true) || it.equals(CALENDAR, ignoreCase = true) }

  /**
   * [body] is what stands between an event's BEGIN and END; a part that is still open there ends with the event. Not
   * [sure]: where the event begins or ends is in doubt already. Parts within parts are followed [MAX_DEPTH] deep, far
   * more than any calendar has: deeper, each END of another name would be compared with all that are open. [same] compares
   * two names.
   */
  fun own(body: List<String>, sure: Boolean = true,
      same: (String, String) -> Boolean = { a, b -> a.equals(b, ignoreCase = true) }): Own {
    if (body.none { begun(it) != null }) return Own(body, unsure = !sure)
    val open = ArrayList<String>()
    val lines = ArrayList<String>(body.size)
    for (line in body) {
      val begun = begun(line)
      val ended = ended(line)
      if (begun != null) {
        if (open.size == MAX_DEPTH) return Own(lines, unsure = true)
        open += begun
      } else if (ended != null) {
        val at = open.indexOfLast { same(it, ended) }
        if (at >= 0) open.subList(at, open.size).clear()
      } else if (open.isEmpty()) lines += line
    }
    return Own(lines, unsure = !sure || open.isNotEmpty())
  }

  /** The name of the part that [line] begins. */
  fun begun(line: String): String? = component(line, "BEGIN:")

  /** The name of the part that [line] ends. */
  fun ended(line: String): String? = component(line, "END:")

  const val CALENDAR = "VCALENDAR"
  const val EVENT = "VEVENT"
  const val MAX_DEPTH = 8
  /** What may stand beside events in a calendar (RFC 5545, 3.6). An alarm may not: it was inside one. */
  private val BESIDE_EVENTS = setOf("VTIMEZONE", "VTODO", "VJOURNAL", "VFREEBUSY", "VAVAILABILITY")

  /** The name in "BEGIN:VALARM"; null for anything else, such as "Begin: 7 PM" from a description that was folded badly. */
  private fun component(line: String, word: String): String? {
    if (!line.startsWith(word, ignoreCase = true)) return null
    return line.substring(word.length).trimEnd()
        .takeIf { name -> name.isNotEmpty() && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' } }
  }
}
