/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import androidx.exifinterface.media.ExifInterface
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject

/**
 * Photo metadata for the screensaver caption — the "taken at <place> · <date>" line,
 * tvOS-style. Read from EXIF, so it only exists for the user's *own* photos: the local
 * folder and SMB (NAS) sources, which decode real image files. The web/CDN sources
 * (Picsum/Unsplash, iCloud/Google shared albums, Immich) serve re-encoded images with
 * EXIF stripped, so there's nothing to show there and the caption is simply hidden.
 *
 * Everything is best-effort: a missing date, absent GPS, or a failed lookup just means
 * less (or no) caption — never a crash and never a blocked slideshow.
 */
object PhotoCaption {

  /**
   * Capture date (epoch millis) and GPS coordinates pulled from a photo's EXIF block. [taken] is the day it was surely
   * taken ([PhotoCaptureDate]): null when the camera's clock was never set, or when only the last edit is known.
   */
  data class Meta(val dateMillis: Long?, val lat: Double?, val lng: Double?, val taken: LocalDate? = null) {
    val hasLocation: Boolean
      get() = lat != null && lng != null

    val isEmpty: Boolean
      get() = dateMillis == null && !hasLocation
  }

  /**
   * Pull capture date + GPS from an already-opened [ExifInterface]. Best-effort. Without [withPlace] the location is
   * not even read.
   */
  fun read(exif: ExifInterface, withPlace: Boolean = true): Meta {
    val dateMillis =
        runCatching {
              val raw =
                  exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                      ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
              raw?.let {
                synchronized(EXIF_DATE) {
                  EXIF_DATE.timeZone = TimeZone.getDefault()
                  EXIF_DATE.parse(it)
                }?.time
              }
            }
            .getOrNull()
    val latLng = if (withPlace) runCatching { exif.getLatLong() }.getOrNull() else null
    return Meta(dateMillis, latLng?.get(0), latLng?.get(1),
        taken = dateMillis?.let { runCatching { PhotoCaptureDate.of(exif) }.getOrNull() })
  }

  // EXIF stores capture time as "yyyy:MM:dd HH:mm:ss". SimpleDateFormat isn't thread-safe,
  // so callers synchronize on it and refresh the current zone before parsing a new photo.
  private val EXIF_DATE =
      SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply { isLenient = false }

  /** Friendly capture date, e.g. "June 22, 2026" in the device locale. Null when absent. */
  fun formatDate(millis: Long?): String? =
      millis?.let { SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date(it)) }

  // --- "On this day" memories ------------------------------------------------

  /**
   * How many years ago (>= 1) a photo was taken, IF it was taken on today's calendar day (same
   * month + day-of-month) in a prior year — the "on this day" test. Returns null when the photo
   * has no date, is from today's own year, or falls on a different day. Pure + deterministic:
   * [now] and the calendar zone are passed in so tests don't depend on the wall clock.
   */
  fun memoryYears(dateMillis: Long?, now: Long = System.currentTimeMillis()): Int? {
    val taken = dateMillis ?: return null
    val cal = java.util.Calendar.getInstance()
    cal.timeInMillis = taken
    val tMonth = cal.get(java.util.Calendar.MONTH)
    val tDay = cal.get(java.util.Calendar.DAY_OF_MONTH)
    val tYear = cal.get(java.util.Calendar.YEAR)
    cal.timeInMillis = now
    val nMonth = cal.get(java.util.Calendar.MONTH)
    val nDay = cal.get(java.util.Calendar.DAY_OF_MONTH)
    val nYear = cal.get(java.util.Calendar.YEAR)
    if (tMonth != nMonth || tDay != nDay) return null
    val years = nYear - tYear
    return if (years >= 1) years else null
  }

  /** A memory badge like "1 year ago today" / "5 years ago today" from [memoryYears]. */
  fun memoryLabel(years: Int): String =
      if (years == 1) "1 year ago today" else "$years years ago today"

  /** The badge for a photo with [meta]: only from a day it was surely taken, so a clock never set makes no memory. */
  fun memory(meta: Meta, now: Long = System.currentTimeMillis()): String? = meta.taken?.let { PhotoCaptureDate.memory(it, now) }

  // --- place names: looked up by [PhotoPlaces] ---------------------------------

  /** Pull a "City, Country" label from a BigDataCloud reverse-geocode JSON body. Pure. */
  internal fun parsePlace(body: String): String? {
    val o = JSONObject(body)
    fun name(key: String): String = if (o.isNull(key)) "" else o.optString(key, "")
    val city = name("city").ifBlank { name("locality") }
    val region = name("principalSubdivision")
    val country = name("countryName")
    val primary = city.ifBlank { region }
    return when {
      primary.isNotBlank() && country.isNotBlank() -> "$primary, $country"
      primary.isNotBlank() -> primary
      country.isNotBlank() -> country
      else -> null
    }
  }
}
