/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.util.Date
import java.util.TimeZone
import kotlin.math.abs
import org.json.JSONObject

/** One of the household's clocks: a tz id, and the name shown for it when that isn't the zone's own city. */
internal data class WorldClock(val zone: String, val name: String? = null) {
  val label: String get() = name ?: worldClockCity(zone)
}

/** Short city label from a tz id, e.g. "America/New_York" → "New York". */
internal fun worldClockCity(zoneId: String): String = zoneId.substringAfterLast('/').replace('_', ' ')

/**
 * The world clock list, shared by both Home widgets and Settings. One clock per zone. The zones keep their original
 * comma-separated setting; names are a separate JSON map ("world_clock_labels", the upstream project's key), so
 * clocks saved before names existed read exactly as they did.
 */
internal object WorldClocks {
  /** Both widgets show the first four that fit. */
  const val ON_WIDGET = 4
  /** Long enough for real city names; the widgets shrink or wrap what doesn't fit. */
  const val MAX_NAME = 40
  private const val DAY_MS = 86_400_000L
  private const val MINUTE_MS = 60_000

  fun load(c: Context): List<WorldClock> {
    val names = decodeNames(ImmortalSettings.worldClockLabels(c))
    return ImmortalSettings.worldClockZones(c).map { WorldClock(it, names[it]) }
  }

  fun save(c: Context, clocks: List<WorldClock>) {
    // A clock taken out, or another name for one: the old text may still have the old name.
    val removal = load(c).any { old -> clocks.none { it.zone == old.zone && (old.name == null || it.name == old.name) } }
    SavedRows.keepDamagedText(processPrefs(c, ImmortalSettings.PREFS), "world_clock_labels", "WorldClocks", ::readNames, removal)
    ImmortalSettings.setWorldClocks(c, clocks.map { it.zone }, encodeNames(clocks))
  }

  /** [same] tells two spellings of one zone apart from two zones ([DeviceZoneData.sameClock] on a Portal). */
  fun add(clocks: List<WorldClock>, zone: String, city: String, same: (String, String) -> Boolean): List<WorldClock> =
      if (clocks.any { same(it.zone, zone) }) clocks else clocks + WorldClock(zone, customName(zone, cleanName(city)))

  fun remove(clocks: List<WorldClock>, zone: String): List<WorldClock> = clocks.filterNot { it.zone == zone }

  /** An empty [text] goes back to the zone's own city. */
  fun rename(clocks: List<WorldClock>, zone: String, text: String): List<WorldClock> =
      clocks.map { if (it.zone == zone) it.copy(name = customName(zone, cleanName(text))) else it }

  private fun customName(zone: String, name: String?): String? = name?.takeIf { it != worldClockCity(zone) }

  /** One tidy line of at most [MAX_NAME] characters, or null when nothing is left. */
  fun cleanName(text: String): String? {
    val line = text.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().replace(SPACES, " ")
    // Never half an emoji.
    return line.take(MAX_NAME).dropLastWhile(Char::isHighSurrogate).trim().ifEmpty { null }
  }

  private fun encodeNames(clocks: List<WorldClock>): String =
      JSONObject().apply { clocks.forEach { clock -> clock.name?.let { put(clock.zone, it) } } }.toString()

  /** A damaged name costs only itself, never the clocks. */
  private fun decodeNames(raw: String?): Map<String, String> = readNames(raw).rows.toMap()

  private fun readNames(raw: String?): SavedRows.Read<Pair<String, String>> =
      SavedRows.readMembers(raw) { (it as? String)?.let(::cleanName) }

  /**
   * How far [there] is from [here] at [now], from both zones' own daylight-saving rules. [there] comes from
   * [ZoneTimes.at]; [here] is the Portal's own zone, so the line agrees with the clock on its screen.
   */
  fun difference(now: Date, there: TimeZone, here: TimeZone): String {
    val minutes = (there.getOffset(now.time) - here.getOffset(now.time)) / MINUTE_MS
    if (minutes == 0) return "Same time as here"
    val h = abs(minutes) / 60
    val m = abs(minutes) % 60
    val amount = when {
      m == 0 -> if (h == 1) "1 hour" else "$h hours"
      h == 0 -> "$m min"
      else -> "$h h $m min"
    }
    return "$amount ${if (minutes > 0) "ahead" else "behind"}"
  }

  /** The date on the clock [there], next to the one [here]. */
  fun day(now: Date, there: TimeZone, here: TimeZone): String {
    fun localDay(zone: TimeZone) = Math.floorDiv(now.time + zone.getOffset(now.time), DAY_MS)
    val days = localDay(there) - localDay(here)
    return if (days > 0) "Tomorrow" else if (days < 0) "Yesterday" else "Today"
  }

  private val SPACES = Regex("\\s+")
}
