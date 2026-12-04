/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Home UX #3 "Photo memory comes alive" (mock h3-after): the Home photo steps through the configured
 * source, one photo per local wall-clock hour, captioned with when it was taken. Pure and
 * deterministic in the hour, so every redraw within an hour agrees (HomePhotoMemoryTest).
 */
internal object HomePhotoMemory {
  const val HOUR_MS = 3_600_000L
  /** The progress dots on the caption's right. */
  const val DOTS = 5
  /** Remote sources download each attempt, so a broken photo falls through to at most this many. */
  const val REMOTE_ATTEMPTS = 3

  /** The local wall-clock hour [nowMs] falls in, counted from the epoch. */
  fun hourOf(nowMs: Long, zone: TimeZone = TimeZone.getDefault()): Long =
      Math.floorDiv(nowMs + zone.getOffset(nowMs), HOUR_MS)

  /** Milliseconds until the next local hour begins (always 1..[HOUR_MS]). */
  fun millisToNextHour(nowMs: Long, zone: TimeZone = TimeZone.getDefault()): Long =
      HOUR_MS - Math.floorMod(nowMs + zone.getOffset(nowMs), HOUR_MS)

  /** The photo for [hour] in a source of [size] photos: consecutive hours step to the next one. */
  fun indexForHour(hour: Long, size: Int): Int =
      if (size <= 0) -1 else Math.floorMod(hour, size.toLong()).toInt()

  /** Indices to try for [hour]: its own photo first, then the following ones (wrapping) if it fails. */
  fun attemptOrder(hour: Long, size: Int): List<Int> {
    val start = indexForHour(hour, size)
    return if (start < 0) emptyList() else List(size) { (start + it) % size }
  }

  /** The caption's dots: [count] of them, [current] the wide one. Null for a single photo. */
  data class Dots(val count: Int, val current: Int)

  fun dots(index: Int, size: Int): Dots? {
    if (size < 2 || index < 0) return null
    val count = minOf(size, DOTS)
    return Dots(count, index % count)
  }

  /**
   * "Saturday, November 22" for a photo taken this year; other years add the year so the weekday
   * is not mistaken for this year's. Null when the date is unknown (the caption omits the line).
   */
  fun dateLine(takenMs: Long?, nowMs: Long, zone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault()): String? {
    if (takenMs == null || takenMs <= 0L) return null
    val sameYear = yearOf(takenMs, zone) == yearOf(nowMs, zone)
    val pattern = if (sameYear) "EEEE, MMMM d" else "EEEE, MMMM d, yyyy"
    return SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(Date(takenMs))
  }

  /** "Family album · a new photo every hour"; a single-photo source just names itself. */
  fun sourceLine(name: String?, size: Int): String? {
    val label = name?.trim()?.takeIf { it.isNotEmpty() }
    return when {
      size < 2 -> label
      label == null -> "A new photo every hour"
      else -> "$label · a new photo every hour"
    }
  }

  /**
   * The source's own name as the settings know it: the Immich album, the shared album's title
   * ([albumTitle], from the album itself), or the folder at the end of a local, SMB or WebDAV path.
   */
  fun sourceName(settings: ScreensaverConfig.Settings, albumTitle: String? = null): String = when {
    settings.usesImmich -> settings.immichAlbumName.orBlank() ?: "Immich"
    settings.usesUrl -> albumTitle.orBlank() ?: "Shared album"
    settings.usesSmb -> lastSegment(settings.smbPath) ?: settings.smbShare.orBlank() ?: "Network share"
    settings.usesDav -> lastSegment(settings.davUrl?.substringAfter("://")?.substringAfter('/', "")) ?: "WebDAV"
    settings.usesFolder -> if (isStorageRoot(settings.folderPath)) ON_THIS_PORTAL
        else lastSegment(settings.folderPath) ?: "Local folder"
    else -> "Hearthpane photos"
  }

  private const val ON_THIS_PORTAL = "Photos on this Portal"
  private val STORAGE_ROOT = Regex("^/(storage/emulated/\\d+|sdcard|storage/self/primary|mnt/sdcard)$")

  /** The whole shared storage ("/storage/emulated/0", "/sdcard"): its last segment ("0") isn't a name. */
  fun isStorageRoot(path: String?): Boolean =
      path?.trim()?.trimEnd('/')?.let { STORAGE_ROOT.matches(it) } == true

  private fun lastSegment(path: String?): String? =
      path?.trim()?.trimEnd('/', '\\')?.substringAfterLast('/')?.substringAfterLast('\\')?.let { segment ->
        runCatching { java.net.URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment)
      }.orBlank()

  private fun String?.orBlank(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

  private fun yearOf(ms: Long, zone: TimeZone): Int =
      Calendar.getInstance(zone).apply { timeInMillis = ms }.get(Calendar.YEAR)
}
