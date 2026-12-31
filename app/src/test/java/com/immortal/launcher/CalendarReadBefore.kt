/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.SimpleDateFormat
import java.time.zone.ZoneRules
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * [CalendarFeed]'s reading as it was at 1.411, when every date made one or two [SimpleDateFormat]: what
 * [CalendarReadSameTimesTest] and [CalendarReadCostTest] compare today's with. Copied, not improved; only [formatter]
 * counts. The limit on the number of events and the days of a repeating event are still [CalendarFeed]'s own.
 */
internal object CalendarReadBefore {
  /** Formatters made since it was last set to 0. */
  var formatters = 0

  private fun formatter(pattern: String, locale: Locale): SimpleDateFormat {
    formatters++
    return SimpleDateFormat(pattern, locale)
  }

  fun parse(ics: String, nowMillis: Long, horizonDays: Int, zones: ZoneTimes?): List<CalendarFeed.Event> {
    val zone = TimeZone.getDefault()
    val locale = Locale.getDefault(Locale.Category.FORMAT)
    val work = CalendarWork()
    val lines = CalendarFeed.unfold(ics)
    val reader = DocumentReader(zone, locale, CalendarZones(lines, zone, zones, work), CalendarExceptions.replacedInstances(lines, work), work)
    val events = eventBodies(lines).mapNotNull { prepareEvent(it, reader) }
    work.finish()
    return evaluateDocument(PreparedDocument(events, zone, locale), nowMillis, horizonDays)
  }

  fun parseDt(p: CalendarProperty, defaultZone: TimeZone, locale: Locale, zones: CalendarZones? = null): CalendarFeed.ParsedDateTime? {
    val v = p.value.substringBefore(',').trim()
    if (v.isEmpty()) return null
    val dateOnly = p.params["VALUE"].equals("DATE", true) || (v.length == 8 && !v.contains('T'))
    return runCatching {
          if (dateOnly) {
            if (v.length != 8 || v.any { it !in '0'..'9' }) return null
            // Validate the civil date separately from local midnight, which may have a DST gap.
            formatter("yyyyMMdd", Locale.US).apply {
              isLenient = false
              timeZone = TimeZone.getTimeZone("UTC")
            }.parse(v) ?: return null
            val cal = Calendar.getInstance(defaultZone, locale)
            cal.clear()
            cal.set(
                v.substring(0, 4).toInt(),
                v.substring(4, 6).toInt() - 1,
                v.substring(6, 8).toInt(),
                0,
                0,
                0)
            CalendarFeed.ParsedDateTime(cal.timeInMillis, true, defaultZone)
          } else {
            val utc = v.endsWith("Z")
            val basic = v.removeSuffix("Z")
            if (basic.length != 15 || basic[8] != 'T' ||
                basic.indices.any { it != 8 && basic[it] !in '0'..'9' }) return null
            if (basic.takeLast(2).toInt() > 60) return null
            // Validate civil fields in UTC, preserving local DST gaps and leap-second conversion.
            formatter("yyyyMMdd'T'HHmmss", Locale.US).apply {
              isLenient = false
              timeZone = TimeZone.getTimeZone("UTC")
            }.parse(basic.dropLast(2) + "00") ?: return null
            val named = if (utc) null else p.params["TZID"]?.let { zones?.of(it) }
            val zone = if (utc) TimeZone.getTimeZone("UTC") else named?.zone ?: defaultZone
            val fmt = formatter("yyyyMMdd'T'HHmmss", Locale.US)
            val rules = named?.rules
            if (rules != null) {
              fmt.timeZone = TimeZone.getTimeZone("UTC")
              val wall = fmt.parse(basic)?.time ?: return null
              return CalendarFeed.ParsedDateTime(CalendarNamedZone.instant(rules, wall), false, zone, rules)
            }
            fmt.timeZone = zone
            CalendarFeed.ParsedDateTime(fmt.parse(basic)?.time ?: return null, false, zone)
          }
        }
        .getOrNull()
  }

  fun parseUntil(v: String, zone: TimeZone): Long? =
      runCatching {
            val s = v.trim()
            if (',' in s || parseDt(CalendarProperty("UNTIL", emptyMap(), s), zone, Locale.US) == null) return null
            if (s.length == 8 && !s.contains('T')) {
              val cal = Calendar.getInstance(zone)
              cal.clear()
              cal.set(s.substring(0, 4).toInt(), s.substring(4, 6).toInt() - 1, s.substring(6, 8).toInt(), 23, 59, 59)
              cal.timeInMillis
            } else {
              val fmt = formatter("yyyyMMdd'T'HHmmss", Locale.US)
              fmt.timeZone = if (s.endsWith("Z")) TimeZone.getTimeZone("UTC") else zone
              fmt.parse(s.removeSuffix("Z"))?.time
            }
          }
          .getOrNull()

  private data class PreparedEvent(
      val start: Long,
      val zone: TimeZone,
      val duration: Long,
      val allDayDays: Int?,
      val title: String,
      val allDay: Boolean,
      val location: String?,
      val rrule: String?,
      val exdates: Set<Long>,
      /** Days (since 1970, in the event's zone) without an occurrence. */
      val exdays: Set<Long>,
      /** Instances with an entry of their own; one set shared by every event with this UID. */
      val replaced: CalendarExceptions.Excluded?,
      /** Set when [zone] alone would be wrong ([CalendarZones.Zone.rules]). */
      val rules: ZoneRules?,
  ) {
    fun leavesOut(at: Long): Boolean {
      if (replaced != null && at in replaced.instants) return true
      if (exdays.isEmpty() && replaced?.days.isNullOrEmpty()) return false
      val day = Math.floorDiv(if (rules != null) CalendarNamedZone.wall(rules, at) else at + zone.getOffset(at), 86_400_000L)
      return day in exdays || (replaced != null && day in replaced.days)
    }
  }
  private data class PreparedDocument(
      val events: List<PreparedEvent>,
      val zone: TimeZone,
      val locale: Locale,
  )

  private fun eventBodies(lines: List<String>): List<List<String>> {
    val bodies = ArrayList<List<String>>()
    var i = 0
    while (i < lines.size) {
      if (lines[i].trim().equals("BEGIN:VEVENT", ignoreCase = true)) {
        var end = i + 1
        while (end < lines.size && !lines[end].trim().equals("END:VEVENT", ignoreCase = true)) end++
        bodies += lines.subList(i + 1, minOf(end, lines.size))
        i = end + 1
      } else i++
    }
    return bodies
  }

  /** What every event of one document is read with. */
  private class DocumentReader(val zone: TimeZone, val locale: Locale, val zones: CalendarZones,
      private val replaced: Map<String, List<CalendarProperty>>, val work: CalendarWork) {
    private val shared = HashMap<Pair<String, Boolean>, CalendarExceptions.Excluded>()

    /** Worked out once per UID (and kind of start), however many events share it. */
    fun replacedOf(uid: String, allDay: Boolean): CalendarExceptions.Excluded? =
        replaced[uid]?.let { instances -> shared.getOrPut(uid to allDay) { excluded(instances, allDay) } }

    fun excluded(values: List<CalendarProperty>, allDay: Boolean) = CalendarExceptions.Excluded(
        values.mapNotNullTo(HashSet()) { value ->
          // An all-day event is excluded by its date, whatever time or zone the exporter wrote with it (Exchange: midnight there).
          parseDt(if (allDay) CalendarExceptions.asDate(value) else value, zone, locale, zones)?.millis
        },
        // A bare date leaves out a timed event's occurrence on that day, in the event's own zone.
        if (allDay) emptySet() else values.mapNotNullTo(HashSet(), CalendarExceptions::bareDay))
  }

  private fun prepareEvent(body: List<String>, reader: DocumentReader): PreparedEvent? {
    val zone = reader.zone
    val locale = reader.locale
    val zones = reader.zones
    var start: Long? = null
    var startZone = zone
    var startRules: ZoneRules? = null
    var startAllDay = false
    var end: Long? = null
    var endAllDay = false
    var title = ""
    var location: String? = null
    var rrule: String? = null
    val excluded = ArrayList<CalendarProperty>()
    for (raw in body) {
      val p = CalendarProperty.parse(raw) ?: continue
      when (p.name.uppercase(Locale.US)) {
        "STATUS" -> if (p.value.equals("CANCELLED", ignoreCase = true)) return null
        "DTSTART" -> parseDt(p, zone, locale, zones)?.let { (m, allDay, parsedZone, rules) ->
          start = m; startAllDay = allDay; startZone = parsedZone; startRules = rules
        }
        "DTEND" -> parseDt(p, zone, locale, zones)?.let { (m, allDay) -> end = m; endAllDay = allDay }
        "SUMMARY" -> title = CalendarFeed.unescapeText(p.value)
        "LOCATION" -> location = CalendarFeed.unescapeText(p.value).ifBlank { null }
        "RRULE" -> rrule = p.value
        "EXDATE" -> p.value.splitToSequence(',').takeWhile { reader.work.spend(CalendarWork.Kind.EXCLUSIONS) }
            .forEach { value -> excluded.add(p.copy(value = value)) }
      }
    }
    val s = start ?: return null
    val own = reader.excluded(excluded, startAllDay)
    // Only a series can have instances replaced.
    val replaced = if (rrule.isNullOrBlank()) null
        else CalendarExceptions.identity(body)?.takeIf { !it.isException }?.let { reader.replacedOf(it.uid, startAllDay) }
    val e = end
    if (title.isBlank()) title = "(busy)"
    val duration = (e ?: s) - s
    val allDayDays = if (startAllDay && (e == null || endAllDay)) {
      // Local date boundaries count calendar days, independent of their UTC offsets.
      if (e == null) 1 else
          ((e + zone.getOffset(e).toLong() - s - zone.getOffset(s).toLong()) /
              (24L * 60 * 60 * 1000)).toInt()
    } else null
    return PreparedEvent(s, startZone, duration, allDayDays, title, startAllDay, location, rrule, own.instants, own.days, replaced, startRules)
  }

  private fun evaluateDocument(document: PreparedDocument, nowMillis: Long, horizonDays: Int,
      work: CalendarWork = CalendarWork()): List<CalendarFeed.Event> {
    val horizonEnd = nowMillis + horizonDays * 24L * 60 * 60 * 1000
    val out = CalendarOccurrenceSelection<CalendarFeed.Event>(500)
    for (event in document.events) {
      val span = event.allDayDays?.toLong()?.times(24L * 60 * 60 * 1000)
          ?: event.duration.coerceAtLeast(0L)
      val earliestStart = runCatching { Math.subtractExact(nowMillis, span) }.getOrDefault(Long.MIN_VALUE)
      val starts = if (event.rrule.isNullOrBlank()) listOf(event.start)
          else if (event.rules != null) CalendarNamedZone.expand(event.rules, event.start, event.rrule, event.exdates,
              horizonEnd, earliestStart, work)
          else CalendarFeed.expandRecurrence(event.start, event.rrule, event.exdates, horizonEnd, earliestStart, event.zone, work,
              portal = document.zone.takeIf { !event.allDay && event.zone.id == "UTC" })
      for (start in starts) {
        if (!event.rrule.isNullOrBlank() && event.leavesOut(start)) continue
        val end = if (event.allDayDays != null) {
          Calendar.getInstance(document.zone, document.locale).apply {
            timeInMillis = start
            add(Calendar.DAY_OF_MONTH, event.allDayDays)
          }.timeInMillis
        } else start + event.duration
        if (end < nowMillis || start > horizonEnd) continue
        out.offer(start) { CalendarFeed.Event(start, end, event.title, event.allDay, event.location) }
      }
    }
    work.finish()
    return out.result()
  }
}
