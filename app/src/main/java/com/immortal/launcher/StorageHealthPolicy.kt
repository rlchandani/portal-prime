/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

/**
 * Pure rules for the "Storage" line on Device health: how much space is left, in plain words.
 * Sizes are decimal (1 GB = 1000 MB), as on Android's own Storage page.
 *
 * The media cache always leaves [MediaCache.HEADROOM_BYTES] (2 GB) free, so a healthy Portal can
 * rest at that number. [GETTING_FULL_BELOW_BYTES] stays under it on purpose.
 */
internal object StorageHealthPolicy {
  private const val MB = 1_000_000L
  private const val GB = 1_000 * MB
  const val GETTING_FULL_BELOW_BYTES = 1_900 * MB
  const val ALMOST_FULL_BELOW_BYTES = 500 * MB

  enum class Status { ROOMY, GETTING_FULL, ALMOST_FULL, UNKNOWN }

  /** The reading to judge by: a disk without a known total size could not be read at all. */
  fun measured(totalBytes: Long, freeBytes: Long): Long? = freeBytes.takeIf { totalBytes > 0L }

  /** Null or less than zero means unknown, never "almost full". Zero is a disk that is really full. */
  fun status(freeBytes: Long?): Status = when {
    freeBytes == null || freeBytes < 0L -> Status.UNKNOWN
    freeBytes < ALMOST_FULL_BELOW_BYTES -> Status.ALMOST_FULL
    freeBytes < GETTING_FULL_BELOW_BYTES -> Status.GETTING_FULL
    else -> Status.ROOMY
  }

  fun label(freeBytes: Long?): String = when (status(freeBytes)) {
    Status.UNKNOWN -> "Not available"
    Status.ROOMY -> "${size(freeBytes ?: 0L)} free"
    Status.GETTING_FULL -> "${size(freeBytes ?: 0L)}, getting full"
    Status.ALMOST_FULL -> "${size(freeBytes ?: 0L)}, almost full"
  }

  /** What to do about it, or null when nothing has to be done. */
  fun advice(freeBytes: Long?): String? =
      if (status(freeBytes) == Status.ALMOST_FULL)
        "Remove an app or some downloaded photos. New chores and reminders may not be saved."
      else null

  /** Whole MB rounded down below 1 GB, one decimal below 10 GB, whole GB from there. */
  private fun size(bytes: Long): String {
    if (bytes < MB) return "Less than 1 MB"
    if (bytes < GB) return "${bytes / MB} MB"
    val tenths = (bytes + GB / 20) / (GB / 10)
    return when {
      tenths >= 100 -> "${(bytes + GB / 2) / GB} GB"
      tenths % 10 == 0L -> "${tenths / 10} GB"
      else -> "${tenths / 10}.${tenths % 10} GB"
    }
  }
}
