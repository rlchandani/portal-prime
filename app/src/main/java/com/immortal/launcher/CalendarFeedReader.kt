/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Locale

/**
 * Worker-only feed sharing. Time and horizon filtering remains fresh for every caller. The last good download of each
 * source is kept for a day: a small one in memory, and any up to 2 MB on [disk], which also outlives a restart.
 */
internal class CalendarFeedReader(
    private val load: (String) -> String?,
    nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val disk: () -> CalendarFeedDisk? = { null },
) {
  private class Unavailable : Exception()
  private data class Saved(val feed: String, val completedAt: Long)
  private val clock = nowMillis
  private val savedLock = Any()
  private val saved = LinkedHashMap<String, Saved>(16, .75f, true)
  private val text = SingleFlightValueCache<String, String>(30_000L, 4, nowMillis,
      retainValue = ::canRetain)

  /** Report refresh failures while retaining only usable data from this exact source. */
  fun read(
      url: String,
      nowMillis: Long,
      horizonDays: Int,
      forceRefresh: Boolean = false,
  ): CalendarFeed.Result {
    val normalized = CalendarFeed.normalizeUrl(url)
    val feed = try { freshLoad(normalized, forceRefresh) }
    catch (error: InterruptedException) { throw error }
    catch (_: Exception) {
      val fallback = savedFeed(normalized) ?: disk()?.get(normalized)
      return CalendarFeed.Result(
          fallback?.let { CalendarFeed.parse(it, nowMillis, horizonDays) } ?: emptyList(),
          unavailable = true)
    }
    // Warm reads update LRU order without renewing the last successful download's age.
    synchronized(savedLock) { saved[normalized] }
    return CalendarFeed.Result(CalendarFeed.parse(feed, nowMillis, horizonDays))
  }

  /** Legacy reader contract: null is empty, transport exceptions propagate. */
  fun fetch(url: String, nowMillis: Long, horizonDays: Int): List<CalendarFeed.Event> {
    val normalized = CalendarFeed.normalizeUrl(url)
    val feed = try { freshLoad(normalized, false) }
        catch (_: Unavailable) { return emptyList() }
    return CalendarFeed.parse(feed, nowMillis, horizonDays)
  }

  private fun freshLoad(normalized: String, refresh: Boolean): String = try {
    text.get(normalized, refresh) {
      val feed = load(normalized) ?: throw Unavailable()
      if (!isCalendar(feed)) throw Unavailable()
      val retain = canRetain(feed)
      synchronized(savedLock) {
        // A newer oversized success supersedes old data but cannot itself be retained.
        saved.remove(normalized)
        if (retain) {
          saved[normalized] = Saved(feed, clock())
          while (saved.size > 4) saved.remove(saved.keys.first())
        }
      }
      disk()?.put(normalized, feed)
      feed
    }
  } catch (error: InterruptedException) {
    Thread.currentThread().interrupt()
    throw error
  }

  private fun savedFeed(normalized: String): String? = synchronized(savedLock) {
    val entry = saved[normalized] ?: return@synchronized null
    val age = clock() - entry.completedAt
    if (age < 0 || age >= MAX_AGE_MILLIS) {
      saved.remove(normalized)
      null
    } else entry.feed
  }

  /**
   * Whether [feed] is one calendar from its BEGIN to its END, asked before either cache sees it: a login page, nothing at
   * all and a download that broke off are not. A stray "Begin:" or "End:" line inside, from a description that was folded
   * badly, harms its own event and at most the ones beside it ([CalendarParts]) and doesn't count here; neither does a
   * whole calendar pasted into an event. Two things would harm more and are refused:
   * a time zone that never ends, as the hours of other events hang on it, and a feed in which no event is whole.
   */
  private fun isCalendar(feed: String): Boolean {
    var begun = false
    var ended = false
    var inZone = false
    var inEvent = false
    var inPaste = false
    var events = 0
    var whole = 0
    for (raw in CalendarFeed.unfold(feed)) {
      val line = raw.trim().trimStart('\uFEFF').trim()
      if (line.isEmpty()) continue
      if (ended) return false
      val begins = CalendarParts.begun(line)?.uppercase(Locale.US)
      val ends = CalendarParts.ended(line)?.uppercase(Locale.US)
      if (!begun) {
        if (begins != CalendarParts.CALENDAR) return false
        begun = true
        continue
      }
      when {
        inPaste -> inPaste = ends != CalendarParts.CALENDAR
        begins == CalendarParts.CALENDAR -> if (inEvent) inPaste = true else return false
        inZone && (begins == CalendarParts.EVENT || begins == ZONE || ends == CalendarParts.CALENDAR) -> return false
        begins == ZONE -> inZone = true
        ends == ZONE -> inZone = false
        begins == CalendarParts.EVENT -> { events++; inEvent = true }
        ends == CalendarParts.EVENT -> { if (inEvent) whole++; inEvent = false }
        ends == CalendarParts.CALENDAR -> ended = true
      }
    }
    return ended && (events == 0 || whole > 0)
  }

  /** Bound both UTF-16 storage and UTF-8 wire size without allocating encoded bytes. */
  private fun canRetain(feed: String): Boolean {
    if (feed.length > MAX_BYTES / 2) return false
    var bytes = 0
    var index = 0
    while (index < feed.length) {
      val character = feed[index++]
      bytes += when {
        character.code <= 0x7f -> 1
        character.code <= 0x7ff -> 2
        Character.isHighSurrogate(character) && index < feed.length &&
            Character.isLowSurrogate(feed[index]) -> { index++; 4 }
        // String's UTF-8 encoder replaces an unpaired surrogate with one '?' byte.
        Character.isSurrogate(character) -> 1
        else -> 3
      }
      if (bytes > MAX_BYTES) return false
    }
    return true
  }

  private companion object {
    const val ZONE = "VTIMEZONE"
    const val MAX_BYTES = 262_144
    const val MAX_AGE_MILLIS = 24 * 60 * 60 * 1_000L
  }
}
