/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** Tells an event's own lines from those of the parts inside it: alarms, and whatever else an exporter puts there. */
internal object CalendarParts {
  /** [unsure]: a part never ended, so lines after it may have been the event's own, its "Private:" among them. */
  class Own(val lines: List<String>, val unsure: Boolean)

  /** [body] is what stands between an event's BEGIN and END; a part that is still open there ends with the event. */
  fun own(body: List<String>): Own {
    if (body.none { component(it, "BEGIN:") != null }) return Own(body, unsure = false)
    val open = ArrayList<String>()
    val lines = ArrayList<String>(body.size)
    for (line in body) {
      val begun = component(line, "BEGIN:")
      val ended = component(line, "END:")
      if (begun != null) open += begun
      else if (ended != null) {
        val at = open.indexOfLast { it.equals(ended, ignoreCase = true) }
        if (at >= 0) open.subList(at, open.size).clear()
      } else if (open.isEmpty()) lines += line
    }
    return Own(lines, unsure = open.isNotEmpty())
  }

  /** The name in "BEGIN:VALARM"; null for anything else, such as "Begin: 7 PM" from a description that was folded badly. */
  private fun component(line: String, word: String): String? {
    if (!line.startsWith(word, ignoreCase = true)) return null
    return line.substring(word.length).trimEnd()
        .takeIf { name -> name.isNotEmpty() && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' } }
  }
}
