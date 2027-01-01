/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.zone.ZoneRules
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/**
 * Read upcoming events from a public iCalendar (.ics) feed URL — no account or API
 * key, the calendar equivalent of [RemoteAlbum]'s public share links. Both Google
 * Calendar and Apple iCloud expose a calendar this way:
 *
 *  - **Google Calendar** → Settings → *Integrate calendar* → "Secret address in
 *    iCal format" (a private `…/basic.ics` URL — keep it private; anyone with it can
 *    read the calendar).
 *  - **Apple iCloud** → Calendar app → share a calendar → *Public Calendar* → a
 *    `webcal://…/.ics` link.
 *
 * This is a deliberately small RFC 5545 reader: it handles line-unfolding, the
 * common `DTSTART`/`DTEND`/`DURATION` forms (UTC `Z`, `TZID=`, floating, and all-day `VALUE=DATE`),
 * `SUMMARY`/`LOCATION` with text escapes, and the recurrence rules people actually
 * use (`RRULE` with `FREQ`/`INTERVAL`/`COUNT`/`UNTIL`, weekly `BYDAY`, the days of
 * monthly and yearly rules, [CalendarRepeatDays], plus `EXDATE`
 * exclusions and moved or cancelled single instances, [CalendarExceptions]). Events explicitly marked `STATUS:CANCELLED` are omitted. Anything it
 * can't make sense of is skipped rather than crashing, and a
 * malformed recurrence falls back to showing the event once — the frame degrades
 * gracefully, like the rest of the screensaver.
 *
 * On a failed refresh [fetch] retains usable events from a bounded last-success cache.
 * [read] also reports the failure so widgets can offer recovery without claiming an empty calendar.
 */
object CalendarFeed {
  @Volatile private var disk: CalendarFeedDisk? = null
  private val feedReader = CalendarFeedReader(::httpGet, disk = { disk })
  private val preparedFeed = CalendarPreparedFeed(
      { ics, zone, locale -> prepareDocument(ics, zone, locale, ZoneTimes.current()) },
      { document, now, days -> evaluateDocument(document, now, days) },
      retainPrepared = { it.events.size <= 2048 })


  /** Where the last good downloads outlive a restart. */
  internal fun keepOn(files: CalendarFeedDisk) {
    disk = files
  }

  /** A single calendar occurrence, already resolved to absolute wall-clock millis. */
  data class Event(
      val startMillis: Long,
      val endMillis: Long,
      val title: String,
      val allDay: Boolean,
      val location: String? = null,
  )

  /** A failed refresh can retain events from the last usable feed. */
  data class Result(val events: List<Event>, val unavailable: Boolean = false)

  // Display windows for the screensaver widget. Stored verbatim in ScreensaverConfig.
  const val RANGE_DAY = "day" // today only
  const val RANGE_3DAY = "3day" // today + next 2 days
  const val RANGE_WEEK = "week" // today + next 6 days
  const val RANGE_AGENDA = "agenda" // the next N events, however far out ("only events")

  /** Clamp a stored range to a known value (defaults to a single day). */
  fun clampRange(v: String?): String =
      when (v) {
        RANGE_DAY, RANGE_3DAY, RANGE_WEEK, RANGE_AGENDA -> v
        else -> RANGE_DAY
      }

  /** Greatest number of rows we ever render, to keep the widget clean. */
  const val MAX_EVENTS = 8

  // --- URL handling -----------------------------------------------------------

  /** True for a structurally valid link with a supported calendar endpoint. */
  fun isSupported(url: String): Boolean {
    if (HIDDEN in url) return false // a [hint] someone turned back into an address
    val uri = calendarUri(url) ?: return false
    return uri.scheme.equals("webcal", ignoreCase = true) ||
        uri.path.orEmpty().contains(".ics", ignoreCase = true) ||
        uri.query.orEmpty().contains(".ics", ignoreCase = true) ||
        isGoogle(uri) || isApple(uri)
  }

  private fun calendarUri(url: String): URI? = runCatching {
    val uri = URI(url.trim()).parseServerAuthority()
    if (uri.isOpaque || uri.host.isNullOrBlank() ||
        uri.scheme?.lowercase(Locale.US) !in setOf("http", "https", "webcal") ||
        (uri.port != -1 && uri.port !in 1..65535)) return@runCatching null
    uri
  }.getOrNull()

  private fun URI.hasHost(domain: String): Boolean {
    val hostname = host.lowercase(Locale.US).trimEnd('.')
    return hostname == domain || hostname.endsWith(".$domain")
  }

  private fun isGoogle(uri: URI): Boolean =
      uri.hasHost("calendar.google.com") ||
          (uri.hasHost("google.com") &&
              (uri.path == "/calendar" || uri.path.orEmpty().startsWith("/calendar/")))

  private fun isApple(uri: URI): Boolean =
      uri.hasHost("icloud.com") || uri.hasHost("apple.com")

  /** Human label based on the calendar host, never on path or query text. */
  fun providerName(url: String): String {
    val uri = calendarUri(url) ?: return "Calendar feed"
    return when {
      isGoogle(uri) -> "Google Calendar"
      isApple(uri) -> "Apple iCloud"
      else -> "Calendar feed"
    }
  }

  private const val HIDDEN = "\u2022\u2022\u2022\u2022"

  /** Names the feed's site without its address, which carries the key. Never a [isSupported] link. */
  fun hint(url: String): String =
      if (url.isBlank()) "" else (calendarUri(url)?.host ?: "Saved link") + "/" + HIDDEN

  /** `webcal://` is just `https://` for a calendar; normalise so we can fetch it. */
  fun normalizeUrl(url: String): String {
    val u = url.trim()
    return when {
      u.startsWith("webcal://", ignoreCase = true) -> "https://" + u.substring("webcal://".length)
      else -> u
    }
  }

  // --- fetch ------------------------------------------------------------------

  /**
   * Fetch and parse the feed, returning every occurrence between [nowMillis] and
   * [nowMillis] + [horizonDays] (already filtered, sorted, and de-duplicated).
   * Retains usable saved events on failure; returns empty when none remain.
   */
  fun fetch(
      url: String,
      nowMillis: Long = System.currentTimeMillis(),
      horizonDays: Int = 45,
  ): List<Event> = read(url, nowMillis, horizonDays).events

  internal fun read(
      url: String,
      nowMillis: Long = System.currentTimeMillis(),
      horizonDays: Int = 45,
      forceRefresh: Boolean = false,
  ): Result = feedReader.read(url, nowMillis, horizonDays, forceRefresh)

  // --- parsing (pure; unit-tested) --------------------------------------------

  /**
   * Pure parse of an iCalendar document. [nowMillis] is the reference "now" (passed
   * in rather than read from the clock so tests are deterministic); occurrences that
   * have already ended, or that start beyond the horizon, are dropped.
   */
  internal fun parse(ics: String, nowMillis: Long, horizonDays: Int = 45): List<Event> =
      preparedFeed.parse(ics, nowMillis, horizonDays)

  /** [parse] with given zone rules (null: only the device's own), uncached. */
  internal fun parse(ics: String, nowMillis: Long, horizonDays: Int, zones: ZoneTimes?,
      report: (String) -> Unit = {}): List<Event> = evaluateDocument(
      prepareDocument(ics, TimeZone.getDefault(), Locale.getDefault(Locale.Category.FORMAT), zones, CalendarWork(report), nowMillis),
      nowMillis, horizonDays, CalendarWork(report))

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
      /** Calendar days a timed event lasts before [duration] begins, for a length in days ([CalendarDuration]). */
      val days: Int = 0,
  ) {
    fun endOf(start: Long): Long = duration + when {
      days == 0 -> start
      rules != null -> CalendarNamedZone.instant(rules, CalendarNamedZone.wall(rules, start) + days * 86_400_000L)
      else -> GregorianCalendar(zone, Locale.US).apply { timeInMillis = start; add(Calendar.DAY_OF_MONTH, days) }.timeInMillis
    }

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

  /** Linear in the feed: each line is read a fixed number of times, and [work] limits what a line can ask for. */
  private fun prepareDocument(ics: String, zone: TimeZone, locale: Locale, zones: ZoneTimes?, work: CalendarWork = CalendarWork(),
      nowMillis: Long = System.currentTimeMillis()): PreparedDocument {
    val lines = unfold(ics)
    val reader = DocumentReader(zone, locale, CalendarZones(lines, zone, zones, work), CalendarExceptions.replacedInstances(lines, work), work)
    val events = nearest(eventBodies(lines), nowMillis, work).mapNotNull { prepareEvent(it, reader) }
    work.finish()
    return PreparedDocument(events, zone, locale)
  }

  private fun eventBodies(lines: List<String>): List<List<String>> {
    val bodies = ArrayList<List<String>>()
    var i = 0
    while (i < lines.size) {
      if (lines[i].trim().equals("BEGIN:VEVENT", ignoreCase = true)) {
        var end = i + 1
        while (end < lines.size && !lines[end].trim().equals("END:VEVENT", ignoreCase = true)) end++
        bodies += ownLines(lines.subList(i + 1, minOf(end, lines.size)))
        i = end + 1
      } else i++
    }
    return bodies
  }

  /**
   * What the event says itself. An e-mail alarm inside it has a SUMMARY of its own ("Alarm notification"), which would
   * replace the event's name and with it the mark that keeps a private event's place hidden.
   */
  private fun ownLines(body: List<String>): List<String> {
    if (body.none { it.startsWith("BEGIN:", ignoreCase = true) }) return body
    var depth = 0
    return body.filter { line ->
      when {
        line.startsWith("BEGIN:", ignoreCase = true) -> { depth++; false }
        line.startsWith("END:", ignoreCase = true) -> { depth = maxOf(0, depth - 1); false }
        else -> depth == 0
      }
    }
  }

  /** All of [bodies], or as many as the limit allows: repeating events and those nearest to now, in feed order. */
  private fun nearest(bodies: List<List<String>>, nowMillis: Long, work: CalendarWork): List<List<String>> {
    val limit = CalendarWork.Kind.EVENTS.limit
    if (bodies.size <= limit) return bodies
    work.leftOut(CalendarWork.Kind.EVENTS, bodies.size - limit)
    val today = Math.floorDiv(nowMillis, 86_400_000L)
    val distance = LongArray(bodies.size) { index ->
      val body = bodies[index]
      if (body.any { it.startsWith("RRULE", ignoreCase = true) }) return@LongArray 0L
      val day = body.firstOrNull { it.startsWith("DTSTART", ignoreCase = true) }?.substringAfterLast(':')?.trim()?.take(8)
      runCatching { LocalDate.parse(day, DateTimeFormatter.BASIC_ISO_DATE).toEpochDay() }.getOrNull()?.let { Math.abs(it - today) } ?: Long.MAX_VALUE
    }
    return bodies.indices.sortedBy { distance[it] }.take(limit).sorted().map(bodies::get)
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
    var length: CalendarDuration? = null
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
        "DURATION" -> length = CalendarDuration.parse(p.value)
        "SUMMARY" -> title = unescapeText(p.value)
        "LOCATION" -> location = unescapeText(p.value).ifBlank { null }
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
    val lasts = length.takeIf { e == null }
    val duration = if (e != null) e - s else lasts?.millis ?: 0L
    val allDayDays = if (startAllDay && (e == null || endAllDay)) {
      // Local date boundaries count calendar days, independent of their UTC offsets.
      if (e == null) (lasts?.run { days + (millis / 86_400_000L).toInt() } ?: 1).coerceAtLeast(1) else
          ((e + zone.getOffset(e).toLong() - s - zone.getOffset(s).toLong()) /
              (24L * 60 * 60 * 1000)).toInt()
    } else null
    return PreparedEvent(s, startZone, duration, allDayDays, title, startAllDay, location, rrule, own.instants, own.days, replaced, startRules,
        days = if (startAllDay) 0 else lasts?.days ?: 0)
  }

  private fun evaluateDocument(document: PreparedDocument, nowMillis: Long, horizonDays: Int,
      work: CalendarWork = CalendarWork()): List<Event> {
    val horizonEnd = nowMillis + horizonDays * 24L * 60 * 60 * 1000
    val out = CalendarOccurrenceSelection<Event>(500)
    for (event in document.events) {
      val span = event.allDayDays?.toLong()?.times(24L * 60 * 60 * 1000)
          ?: (event.duration.coerceAtLeast(0L) + if (event.days > 0) (event.days + 1) * 86_400_000L else 0L)
      val earliestStart = runCatching { Math.subtractExact(nowMillis, span) }.getOrDefault(Long.MIN_VALUE)
      val starts = if (event.rrule.isNullOrBlank()) listOf(event.start)
          else if (event.rules != null) CalendarNamedZone.expand(event.rules, event.start, event.rrule, event.exdates,
              horizonEnd, earliestStart, work)
          else expandRecurrence(event.start, event.rrule, event.exdates, horizonEnd, earliestStart, event.zone, work,
              portal = document.zone.takeIf { !event.allDay && event.zone.id == "UTC" })
      for (start in starts) {
        if (!event.rrule.isNullOrBlank() && event.leavesOut(start)) continue
        val end = if (event.allDayDays != null) {
          Calendar.getInstance(document.zone, document.locale).apply {
            timeInMillis = start
            add(Calendar.DAY_OF_MONTH, event.allDayDays)
          }.timeInMillis
        } else event.endOf(start)
        if (end < nowMillis || start > horizonEnd) continue
        out.offer(start) { Event(start, end, event.title, event.allDay, event.location) }
      }
    }
    work.finish()
    return out.result()
  }

  /**
   * Unfold RFC 5545 continuation lines: a CRLF (or LF) followed by a space or tab is
   * a fold of the previous logical line.
   */
  internal fun unfold(ics: String): List<String> {
    val rawLines = ics.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    val out = ArrayList<String>(rawLines.size)
    // The last line of [out] with its folds; joined once, or a line of a thousand folds is copied a thousand times.
    val folded = StringBuilder()
    for (line in rawLines) {
      if (line.isNotEmpty() && (line[0] == ' ' || line[0] == '\t') && out.isNotEmpty()) {
        folded.append(line, 1, line.length)
      } else {
        if (out.isNotEmpty() && folded.length > out.last().length) out[out.size - 1] = folded.toString()
        out.add(line)
        folded.setLength(0)
        folded.append(line)
      }
    }
    if (out.isNotEmpty() && folded.length > out.last().length) out[out.size - 1] = folded.toString()
    return out
  }

  /**
   * Parse a date/date-time property to absolute millis. Returns the instant and
   * whether it's an all-day (date-only) value and its recurrence timezone. Handles:
   *  - `VALUE=DATE` or bare `yyyyMMdd` → local midnight, all-day
   *  - `yyyyMMdd'T'HHmmss'Z'` → UTC
   *  - `;TZID=Zone:yyyyMMdd'T'HHmmss` → that zone, as [CalendarZones] reads the name
   *  - `yyyyMMdd'T'HHmmss` → device-local (floating)
   *
   * EXDATE lists are split by the caller so every value retains the property's parameters.
   */
  internal data class ParsedDateTime(val millis: Long, val allDay: Boolean, val zone: TimeZone, val rules: ZoneRules? = null)

  internal fun parseDt(p: CalendarProperty, defaultZone: TimeZone, locale: Locale, zones: CalendarZones? = null): ParsedDateTime? {
    val v = p.value.substringBefore(',').trim()
    if (v.isEmpty()) return null
    val dateOnly = p.params["VALUE"].equals("DATE", true) || (v.length == 8 && !v.contains('T'))
    return runCatching {
          if (dateOnly) {
            if (v.length != 8 || v.any { it !in '0'..'9' }) return null
            // Refuse an impossible date separately from local midnight, which may have a DST gap.
            utcMidnight(v)
            val cal = Calendar.getInstance(defaultZone, locale)
            cal.clear()
            cal.set(number(v, 0, 4), number(v, 4, 6) - 1, number(v, 6, 8), 0, 0, 0)
            ParsedDateTime(cal.timeInMillis, true, defaultZone)
          } else {
            val utc = v.endsWith("Z")
            val basic = v.removeSuffix("Z")
            if (basic.length != 15 || basic[8] != 'T' ||
                basic.indices.any { it != 8 && basic[it] !in '0'..'9' }) return null
            val hour = number(basic, 9, 11)
            val minute = number(basic, 11, 13)
            val second = number(basic, 13, 15)
            // Second 60 is a leap second and counts as the next minute's first.
            if (hour > 23 || minute > 59 || second > 60) return null
            // The clock time as if it were UTC. The date must exist; a time skipped by a clock change may not.
            val wall = utcMidnight(basic) + ((hour * 60L + minute) * 60L + second) * 1000L
            if (utc) return ParsedDateTime(wall, false, TimeZone.getTimeZone("UTC"))
            val named = p.params["TZID"]?.let { zones?.of(it) }
            val zone = named?.zone ?: defaultZone
            val rules = named?.rules
            if (rules != null) return ParsedDateTime(CalendarNamedZone.instant(rules, wall), false, zone, rules)
            // java.util decides about skipped and repeated times, with the zone's own data.
            val local = GregorianCalendar(zone, Locale.US)
            local.clear()
            local.set(number(basic, 0, 4), number(basic, 4, 6) - 1, number(basic, 6, 8), hour, minute, second)
            ParsedDateTime(local.timeInMillis, false, zone)
          }
        }
        .getOrNull()
  }

  /** The number in [text] from [from] up to but not including [end]; the caller has checked that these are all digits. */
  private fun number(text: String, from: Int, end: Int): Int {
    var result = 0
    for (i in from until end) result = result * 10 + (text[i] - '0')
    return result
  }

  /** Midnight UTC of the `yyyyMMdd` that [text] starts with; throws when there is no such date. */
  private fun utcMidnight(text: String): Long {
    val year = number(text, 0, 4)
    val month = number(text, 4, 6)
    val day = number(text, 6, 8)
    if (year >= FIRST_GREGORIAN_YEAR) return LocalDate.of(year, month, day).toEpochDay() * 86_400_000L
    // java.time has no Julian calendar, which java.util uses for older dates.
    val julian = GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.US)
    julian.clear()
    julian.isLenient = false
    julian.set(year, month - 1, day, 0, 0, 0)
    return julian.timeInMillis
  }

  /** The first whole year in which java.util and java.time name every day alike. */
  private const val FIRST_GREGORIAN_YEAR = 1583

  /** Resolve `\n`, `\,`, `\;`, `\\` text escapes used in SUMMARY/LOCATION. */
  internal fun unescapeText(s: String): String {
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
      val c = s[i]
      if (c == '\\' && i + 1 < s.length) {
        when (s[i + 1]) {
          'n', 'N' -> sb.append(' ')
          ',', ';', '\\' -> sb.append(s[i + 1])
          else -> sb.append(s[i + 1])
        }
        i += 2
      } else {
        sb.append(c)
        i++
      }
    }
    return sb.toString().trim()
  }

  /**
   * Expand an RRULE into occurrence start-times up to [horizonEnd]. Supports the
   * common shapes (FREQ DAILY/WEEKLY/MONTHLY/YEARLY, INTERVAL, COUNT, UNTIL,
   * weekly BYDAY with WKST, and the days [CalendarRepeatDays] reads); on anything unexpected it
   * falls back to a single occurrence so the event still shows once.
   */
  internal fun expandRecurrence(
      start: Long,
      rrule: String,
      exdates: Collection<Long>,
      horizonEnd: Long,
      notBefore: Long? = null,
      zone: TimeZone = TimeZone.getDefault(),
      /** Stops the expansion, keeping what it has, when it runs out. */
      work: CalendarWork? = null,
      /** The Portal's zone, only for a start written in UTC ([CalendarRepeatDays.of]). */
      portal: TimeZone? = null,
  ): List<Long> =
      runCatching {
            val rules =
                rrule
                    .split(';')
                    .mapNotNull {
                      val eq = it.indexOf('=')
                      if (eq > 0) it.substring(0, eq).uppercase(Locale.US) to it.substring(eq + 1)
                      else null
                    }
                    .toMap()
            val freq = rules["FREQ"]?.uppercase(Locale.US) ?: return@runCatching listOf(start)
            val interval = rules["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val count = rules["COUNT"]?.toIntOrNull()
            val until = rules["UNTIL"]?.let {
              parseUntil(it, zone) ?: return@runCatching listOf(start)
            }
            val byDay =
                rules["BYDAY"]?.split(',')?.mapNotNull { weekdayOf(it.trim()) }?.distinct()?.takeIf {
                  it.isNotEmpty()
                }

            val cap = 366
            val out = ArrayList<Long>()
            val exSet = exdates as? Set<Long> ?: exdates.toHashSet()
            fun step(count: Int = 1) = work == null || work.spend(CalendarWork.Kind.REPEAT_STEPS, count)
            val cal = Calendar.getInstance(zone)
            cal.timeInMillis = start
            // RFC 5545: COUNT counts generated occurrences; EXDATE then removes some
            // from that set. So we track generation separately from what we keep.
            var generated = 0L

            // Emit one occurrence (subject to EXDATE). Returns false once we've run
            // past UNTIL / the horizon, so the caller can stop generating.
            fun emit(t: Long): Boolean {
              if (until != null && t > until) return false
              if (t > horizonEnd) return false
              if (t !in exSet) out.add(t)
              return true
            }

            if (freq == "WEEKLY" && byDay != null) {
              // Walk week by week (INTERVAL weeks apart); within each week emit every
              // listed weekday, preserving the original time-of-day.
              val hour = cal.get(Calendar.HOUR_OF_DAY)
              val min = cal.get(Calendar.MINUTE)
              val sec = cal.get(Calendar.SECOND)
              // Move to the day that starts this event's week: Monday, unless the rule says otherwise.
              val firstDay = rules["WKST"]?.let { weekdayOf(it.trim()) } ?: Calendar.MONDAY
              val offsets = byDay.map { Math.floorMod(it - firstDay, 7) }.sorted()
              val weekStart = Calendar.getInstance(zone)
              weekStart.timeInMillis = start
              weekStart.set(Calendar.HOUR_OF_DAY, hour)
              weekStart.set(Calendar.MINUTE, min)
              weekStart.set(Calendar.SECOND, sec)
              weekStart.set(Calendar.MILLISECOND, 0)
              weekStart.add(Calendar.DAY_OF_MONTH, -Math.floorMod(weekStart.get(Calendar.DAY_OF_WEEK) - firstDay, 7))
              fun occurrence(offset: Int): Long = (weekStart.clone() as Calendar).run {
                add(Calendar.DAY_OF_MONTH, offset)
                // A clock change can have moved the start of a week to another hour; that must not carry over.
                if (get(Calendar.HOUR_OF_DAY) != hour || get(Calendar.MINUTE) != min) {
                  set(Calendar.HOUR_OF_DAY, hour)
                  set(Calendar.MINUTE, min)
                }
                timeInMillis
              }
              val skipped = recurrencePeriodsBefore(weekStart, notBefore, "WEEKLY", interval)
              if (!step(1 + skipped.coerceAtMost(366L).toInt())) return@runCatching out
              if (skipped > 0) {
                val firstWeek = offsets.count { occurrence(it) >= start }
                generated = firstWeek.toLong() + (skipped - 1) * byDay.size
                advanceRecurrence(weekStart, "WEEKLY", interval, skipped)
              }
              var weeks = 0
              var attemptedWeeks = 0
              while (weeks < cap && attemptedWeeks++ < cap + 4) {
                if (!step(byDay.size)) return@runCatching out
                var anyInHorizon = false
                for (offset in offsets) {
                  val t = occurrence(offset)
                  if (t < start) continue // skip days before the series actually begins
                  anyInHorizon = anyInHorizon || t <= horizonEnd
                  if (count != null && generated >= count.toLong()) return@runCatching out
                  generated++
                  if (!emit(t) && until != null) return@runCatching out
                }
                if (!anyInHorizon && weekStart.timeInMillis > horizonEnd) break
                if (notBefore == null || weekStart.timeInMillis >= notBefore) weeks++
                advanceCalendar(weekStart, Calendar.DAY_OF_MONTH, 7L * interval)
              }
              return@runCatching out
            }

            CalendarRepeatDays.of(rules, start, zone, portal)?.let { days ->
              // An UNTIL that is only a date ends with that day where the days are counted.
              val end = rules["UNTIL"]?.let { parseUntil(it, days.zone) }
              return@runCatching days.expand(start,
                  CalendarRepeatDays.Limits(interval, count, end, exSet, horizonEnd, notBefore, work))
            }

            val skipped = recurrencePeriodsBefore(cal, notBefore, freq, interval)
            generated = skipped
            if (count != null && generated >= count.toLong()) return@runCatching out
            if (!step(1 + skipped.coerceAtMost(366L).toInt())) return@runCatching out
            advanceRecurrence(cal, freq, interval, skipped)
            var iterations = 0
            var attemptedPeriods = 0
            while (iterations < cap && attemptedPeriods++ < cap + 4) {
              if (!step()) break
              if (count != null && generated >= count.toLong()) break
              val t = cal.timeInMillis
              generated++
              if (!emit(t)) {
                if (t > horizonEnd && (until == null || t > until)) break
              }
              when (freq) {
                "DAILY" -> cal.add(Calendar.DAY_OF_MONTH, interval)
                "WEEKLY" -> advanceCalendar(cal, Calendar.DAY_OF_MONTH, 7L * interval)
                "MONTHLY" -> cal.add(Calendar.MONTH, interval)
                "YEARLY" -> cal.add(Calendar.YEAR, interval)
                else -> return@runCatching listOf(start)
              }
              if (notBefore == null || t >= notBefore) iterations++
            }
            out
          }
          .getOrDefault(listOf(start))

  /** Leave two periods before the overlap boundary for offset changes and partial weeks. */
  private fun recurrencePeriodsBefore(
      start: Calendar, notBefore: Long?, freq: String, interval: Int,
  ): Long {
    if (notBefore == null || notBefore <= start.timeInMillis) return 0L
    val target = (start.clone() as Calendar).apply { timeInMillis = notBefore }
    val distance = when (freq) {
      "DAILY", "WEEKLY" ->
          Math.floorDiv(notBefore, 86_400_000L) - Math.floorDiv(start.timeInMillis, 86_400_000L)
      "MONTHLY" ->
          (target.get(Calendar.YEAR).toLong() - start.get(Calendar.YEAR)) * 12 +
              target.get(Calendar.MONTH) - start.get(Calendar.MONTH)
      "YEARLY" -> target.get(Calendar.YEAR).toLong() - start.get(Calendar.YEAR)
      else -> return 0L
    }
    val step = interval.toLong() * if (freq == "WEEKLY") 7 else 1
    return (distance / step - 2).coerceAtLeast(0L)
  }

  /** Calendar.add takes an Int; split a large seek without overflowing that argument. */
  private fun advanceCalendar(calendar: Calendar, field: Int, amount: Long) {
    var remaining = amount
    while (remaining > 0) {
      val step = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
      calendar.add(field, step)
      remaining -= step
    }
  }

  private fun advanceRecurrence(calendar: Calendar, freq: String, interval: Int, periods: Long) {
    if (periods == 0L) return
    val field = when (freq) {
      "DAILY", "WEEKLY" -> Calendar.DAY_OF_MONTH
      "MONTHLY" -> Calendar.MONTH
      else -> Calendar.YEAR
    }
    val step = interval.toLong() * if (freq == "WEEKLY") 7 else 1
    // Retain normalization across every period the original expansion could visit,
    // including local times inside a daylight-saving gap, before seeking farther.
    val prefix = periods.coerceAtMost(366L).toInt()
    repeat(prefix) { advanceCalendar(calendar, field, step) }
    var remaining = periods - prefix
    if (remaining == 0L) return
    if (freq == "DAILY" || freq == "WEEKLY") {
      advanceCalendar(calendar, Calendar.DAY_OF_MONTH, remaining * step)
      return
    }
    fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
    val cycle = if (freq == "MONTHLY") 4800 else 400
    val phaseLength = cycle / gcd(interval, cycle)
    val minimumDay = if (freq == "YEARLY") {
      if (calendar.get(Calendar.MONTH) == Calendar.FEBRUARY) 28 else 31
    } else {
      val month = calendar.get(Calendar.MONTH)
      val monthStride = interval % 12
      (0 until 12 / gcd(monthStride, 12)).minOf { offset ->
        when ((month + offset * monthStride) % 12) {
          Calendar.FEBRUARY -> 28
          Calendar.APRIL, Calendar.JUNE, Calendar.SEPTEMBER, Calendar.NOVEMBER -> 30
          else -> 31
        }
      }
    }
    // Preserve sequential Calendar.add's existing day clamping before jumping.
    // Once the reachable minimum or a full Gregorian phase is visited, it cannot clamp further.
    var examined = 0
    while (remaining > 0 && examined < phaseLength &&
        calendar.get(Calendar.DAY_OF_MONTH) > minimumDay) {
      calendar.add(field, interval)
      remaining--
      examined++
    }
    advanceCalendar(calendar, field, remaining * interval)
  }

  /** RRULE UNTIL is a date or UTC date-time; resolve to millis. */
  internal fun parseUntil(v: String, zone: TimeZone): Long? =
      runCatching {
            val s = v.trim()
            if (',' in s) return null
            val parsed = parseDt(CalendarProperty("UNTIL", emptyMap(), s), zone, Locale.US) ?: return null
            if (parsed.allDay) {
              val cal = Calendar.getInstance(zone)
              cal.clear()
              cal.set(number(s, 0, 4), number(s, 4, 6) - 1, number(s, 6, 8), 23, 59, 59)
              cal.timeInMillis
            } else parsed.millis
          }
          .getOrNull()

  /** "MO","TU",… (optionally prefixed like "2MO") → Calendar.DAY_OF_WEEK. */
  private fun weekdayOf(token: String): Int? {
    val day = token.takeLast(2).uppercase(Locale.US)
    return when (day) {
      "SU" -> Calendar.SUNDAY
      "MO" -> Calendar.MONDAY
      "TU" -> Calendar.TUESDAY
      "WE" -> Calendar.WEDNESDAY
      "TH" -> Calendar.THURSDAY
      "FR" -> Calendar.FRIDAY
      "SA" -> Calendar.SATURDAY
      else -> null
    }
  }

  // --- windowing (pure; unit-tested) ------------------------------------------

  /**
   * Pick the events to show for a display [range], relative to [nowMillis]. For the
   * day/3-day/week ranges this is everything that overlaps the window [now → end of
   * the Nth day]; for the agenda range it's simply the next [MAX_EVENTS] events,
   * however far out. Already-finished events are dropped either way.
   */
  fun window(events: List<Event>, range: String, nowMillis: Long): List<Event> = windowOf(events, range, nowMillis).events

  /** The [events] to show, of [total] in the range. "Upcoming" has no end and promises no more than it shows. */
  class Window(val events: List<Event>, val total: Int)

  fun windowOf(events: List<Event>, range: String, nowMillis: Long): Window {
    val live = events.filter { it.endMillis > nowMillis }.sortedBy { it.startMillis }
    if (range == RANGE_AGENDA) return live.take(MAX_EVENTS).let { Window(it, it.size) }
    val days =
        when (range) {
          RANGE_WEEK -> 7
          RANGE_3DAY -> 3
          else -> 1
        }
    val cal = Calendar.getInstance()
    cal.timeInMillis = nowMillis
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    cal.add(Calendar.DAY_OF_MONTH, days)
    val windowEnd = cal.timeInMillis // exclusive: start of the day after the window
    val inRange = live.filter { it.startMillis < windowEnd }
    return Window(inRange.take(MAX_EVENTS), inRange.size)
  }

  // --- net --------------------------------------------------------------------

  private fun httpGet(spec: String): String? {
    val c = URL(spec).openConnection() as HttpURLConnection
    return CalendarFeedHttp.fetch(c)
  }
}
