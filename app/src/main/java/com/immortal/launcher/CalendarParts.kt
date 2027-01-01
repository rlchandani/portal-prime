/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** Tells an event's own lines from those of the parts inside it: alarms, and whatever else an exporter puts there. */
internal object CalendarParts {
  /**
   * [unsure]: the event or a part of it never ended, so nobody knows which lines were the event's own, a "Private:"
   * among them.
   */
  class Own(val lines: List<String>, val unsure: Boolean)

  /**
   * Every event of an unfolded feed. One without an END stops where the next begins or the calendar ends, so a damaged
   * event never takes another one with it.
   */
  fun events(lines: List<String>): List<Own> {
    val found = ArrayList<Own>()
    var i = 0
    while (i < lines.size) {
      if (!begun(lines[i]).equals(EVENT, ignoreCase = true)) { i++; continue }
      var end = i + 1
      while (end < lines.size && !stopsEvent(lines[end])) end++
      val whole = end < lines.size && ended(lines[end]).equals(EVENT, ignoreCase = true)
      found += own(lines.subList(i + 1, end), whole)
      i = if (whole) end + 1 else end
    }
    return found
  }

  private fun stopsEvent(line: String): Boolean = begun(line).equals(EVENT, ignoreCase = true) ||
      ended(line).let { it.equals(EVENT, ignoreCase = true) || it.equals(CALENDAR, ignoreCase = true) }

  /**
   * [body] is what stands between an event's BEGIN and END; a part that is still open there ends with the event. Not
   * [whole]: the event's own END is missing.
   */
  fun own(body: List<String>, whole: Boolean = true): Own {
    if (body.none { begun(it) != null }) return Own(body, unsure = !whole)
    val open = ArrayList<String>()
    val lines = ArrayList<String>(body.size)
    for (line in body) {
      val begun = begun(line)
      val ended = ended(line)
      if (begun != null) open += begun
      else if (ended != null) {
        val at = open.indexOfLast { it.equals(ended, ignoreCase = true) }
        if (at >= 0) open.subList(at, open.size).clear()
      } else if (open.isEmpty()) lines += line
    }
    return Own(lines, unsure = !whole || open.isNotEmpty())
  }

  /** The name of the part that [line] begins. */
  fun begun(line: String): String? = component(line, "BEGIN:")

  /** The name of the part that [line] ends. */
  fun ended(line: String): String? = component(line, "END:")

  const val CALENDAR = "VCALENDAR"
  const val EVENT = "VEVENT"

  /** The name in "BEGIN:VALARM"; null for anything else, such as "Begin: 7 PM" from a description that was folded badly. */
  private fun component(line: String, word: String): String? {
    if (!line.startsWith(word, ignoreCase = true)) return null
    return line.substring(word.length).trimEnd()
        .takeIf { name -> name.isNotEmpty() && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' } }
  }
}
