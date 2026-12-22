/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.exifinterface.media.ExifInterface
import java.io.InputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * The day a photo was taken, from the photo's own data only ("Photo date" on the photo screen). It is the camera's
 * calendar day where it was, so no time zone is applied. Only EXIF DateTimeOriginal counts: DateTime is the last edit,
 * DateTimeDigitized is when a print was scanned, and a file's date is when it was copied. Location is never read here.
 */
internal object PhotoCaptureDate {
  private val EXIF = Regex("""^(\d{4})[:-](\d{2})[:-](\d{2})[ T](\d{2}):(\d{2}):(\d{2})""")
  private const val FIRST_PHOTOGRAPH_YEAR = 1826
  /** Where a camera's clock starts after its battery was out: the first of January of one of these. */
  private val CLOCK_START_YEARS = setOf(1904, 1970, 1980, 1990, 2000, 2001, 2002, 2003, 2004, 2005)

  /** The day in EXIF [text], or null when it says nothing trustworthy. [today] refuses dates that haven't happened. */
  fun parse(text: String?, today: LocalDate = LocalDate.now()): LocalDate? {
    val parts = EXIF.find(text?.trim() ?: return null)?.groupValues?.drop(1)?.map { it.toInt() } ?: return null
    val (year, month, day) = parts
    val day0 = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return null
    // A clock that was never set runs on from there all day, and in any year from midnight exactly. A real New Year's
    // photo of those years is lost with it: no date is better than a wrong one.
    val clockReset = month == 1 && day == 1 && (year in CLOCK_START_YEARS || parts.drop(3).all { it == 0 })
    // One day of slack: the photo may come from a time zone ahead of this home.
    return day0.takeUnless { clockReset || year < FIRST_PHOTOGRAPH_YEAR || it.isAfter(today.plusDays(1)) }
  }

  fun of(exif: ExifInterface): LocalDate? = parse(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))

  /** [day] the way this household writes dates, like the clock's own date line ([DateFormatter]). */
  fun label(day: LocalDate, locale: Locale = Locale.getDefault()): String =
      DateFormatter.format(Date.from(day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant()), "yMMMMd", locale)

  /** "3 years ago today" for [day], the photo caption's own rule ([PhotoCaption.memoryYears]); null on other days. */
  fun memory(day: LocalDate, now: Long = System.currentTimeMillis()): String? =
      PhotoCaption.memoryYears(day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), now)
          ?.let(PhotoCaption::memoryLabel)

  /** One date for everything on screen: a pair taken on different days, or with one unknown, shows none. */
  fun shared(days: List<LocalDate?>): LocalDate? = days.firstOrNull()?.takeIf { first -> days.all { it == first } }

  /** Text size in sp for a screen [shortSideDp] across: small and quiet, and in step with the screen. */
  fun textSp(shortSideDp: Float): Float = (shortSideDp * .018f).coerceIn(MIN_SP, MAX_SP)

  private const val MIN_SP = 16f
  private const val MAX_SP = 26f
}

/**
 * Capture days by photo, each photo's data read once and "nothing known" remembered too. A read that failed (the NAS was
 * away) says nothing about the photo: it is tried again when the photo comes round, [MAX_TRIES] times in all. Reads run
 * on the caller's worker thread; [known] never reads. Holds days only, no paths beyond the keys it was given and nothing else from
 * the photo.
 */
internal class PhotoCaptureDates(private val limit: Int = LIMIT) {
  class Known(val day: LocalDate?)

  private val days = object : LinkedHashMap<String, Known>(16, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Known>): Boolean = size > limit
  }

  private val failures = object : LinkedHashMap<String, Int>(16, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>): Boolean = size > limit
  }

  fun known(photo: String): Known? = synchronized(days) { days[photo] }

  /** Worker thread only. Null from [open] means it could not be opened. */
  fun read(photo: String, open: () -> ExifInterface?): LocalDate? {
    known(photo)?.let { return it.day }
    val answer = runCatching { open()?.let { Known(PhotoCaptureDate.of(it)) } }.getOrNull()
    synchronized(days) {
      if (answer != null) { days[photo] = answer; failures.remove(photo) }
      else {
        val tries = (failures[photo] ?: 0) + 1
        if (tries < MAX_TRIES) failures[photo] = tries else { failures.remove(photo); days[photo] = Known(null) }
      }
    }
    return answer?.day
  }

  /** From a file already on this Portal (a folder photo, or a download before it is scaled). */
  fun readFile(photo: String, path: String): LocalDate? = read(photo) { ExifInterface(path) }

  fun readStream(photo: String, open: () -> InputStream?): LocalDate? =
      read(photo) { open()?.use { ExifInterface(it) } }

  companion object {
    private const val LIMIT = 600
    const val MAX_TRIES = 3
  }
}

/**
 * The part of the screen a changing caption keeps to itself. Paper layouts move a print out of the way of what is
 * drawn over it; a date that comes and goes would move the print under it with every photo, so its place only grows
 * until [key] (what shares the cell) changes.
 */
internal class StickyArea {
  data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int)

  private var key: Any? = null
  private var kept: Area? = null

  fun hold(key: Any?, now: Area?): Area? {
    if (key != this.key) { this.key = key; kept = null }
    val before = kept
    kept = when {
      now == null -> before
      before == null -> now
      else -> Area(minOf(before.left, now.left), minOf(before.top, now.top), maxOf(before.right, now.right),
          maxOf(before.bottom, now.bottom))
    }
    return kept
  }
}
