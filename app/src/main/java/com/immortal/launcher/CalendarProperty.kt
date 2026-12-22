/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Locale

/** One unfolded iCalendar line: `NAME;PARAM=value;PARAM="quoted: value":the value`. Parameter names are upper case. */
internal data class CalendarProperty(val name: String, val params: Map<String, String>, val value: String) {
  companion object {
    /** Null for a line without a value. Inside double quotes `:` and `;` belong to the parameter (RFC 5545, 3.2). */
    fun parse(line: String): CalendarProperty? {
      if (line.isBlank()) return null
      return split(line, quotes = true)
          // A quote that never closes would swallow the value: read such a line as if quotes meant nothing.
          ?: split(line, quotes = false)
    }

    private fun split(line: String, quotes: Boolean): CalendarProperty? {
      val parts = ArrayList<String>()
      var from = 0
      var quoted = false
      for (i in line.indices) {
        val c = line[i]
        if (c == '"') quoted = quotes && !quoted
        if (quoted || (c != ';' && c != ':')) continue
        parts += line.substring(from, i)
        from = i + 1
        if (c == ':') return CalendarProperty(parts[0], params(parts), line.substring(from))
      }
      return null
    }

    private fun params(parts: List<String>): Map<String, String> = parts.drop(1).mapNotNull { part ->
      val eq = part.indexOf('=')
      if (eq > 0) part.substring(0, eq).uppercase(Locale.US) to part.substring(eq + 1).trim('"') else null
    }.toMap()
  }
}
