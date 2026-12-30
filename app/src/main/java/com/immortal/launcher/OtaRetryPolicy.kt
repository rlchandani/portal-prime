/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** Backoff state after the install confirmation for [versionCode] didn't go through. */
internal data class OtaConfirmRetry(
    val versionCode: Long,
    val failures: Int,
    val nextAtElapsedMs: Long,
)

/**
 * Retry schedule for [OtaError.CONFIRM_FAILED]. Unlike an APK Android rejected, a confirmation
 * that never went through (dialog covered, dismissed early, timed out) is worth retrying soon —
 * the old path blocked the version until the next 6-hour fetch. Retries still pass
 * [OtaIdlePolicy], so they only happen while the Portal is idle; the cap keeps a persistently
 * failing device to about one screen wake an hour.
 */
internal object OtaRetryPolicy {
  private const val MINUTE_MS = 60_000L
  val BACKOFF_MS = listOf(2 * MINUTE_MS, 5 * MINUTE_MS, 15 * MINUTE_MS, 30 * MINUTE_MS, 60 * MINUTE_MS)

  fun backoffMs(failures: Int): Long = BACKOFF_MS[(failures - 1).coerceIn(0, BACKOFF_MS.lastIndex)]

  /** The next retry after another confirmation failure; a different version starts over. */
  fun afterFailure(previous: OtaConfirmRetry?, versionCode: Long, nowElapsedMs: Long): OtaConfirmRetry {
    val failures = if (previous?.versionCode == versionCode) previous.failures + 1 else 1
    return OtaConfirmRetry(versionCode, failures, nowElapsedMs + backoffMs(failures))
  }

  /** Whether an automatic install of [versionCode] may run now. */
  fun due(retry: OtaConfirmRetry?, versionCode: Long, nowElapsedMs: Long): Boolean =
      retry == null || retry.versionCode != versionCode || nowElapsedMs >= retry.nextAtElapsedMs
}

/** The pause after the download of [versionCode] broke off. Kept apart from [OtaConfirmRetry]. */
internal data class OtaDownloadRetry(val versionCode: Long, val failures: Int, val nextAtElapsedMs: Long)

/**
 * Whether an update is worth downloading now. One that doesn't fit isn't, except once every
 * [OtaConstants.TIGHT_TRY_MS]; a download that broke off waits longer each time, at most six hours. Both hold back
 * only this Portal's own tries: "Update now" goes ahead after a broken download, though not without space. When the
 * free space can't be read ([freeBytes] gives 0 or throws) the download is tried. Updater thread only.
 */
internal class OtaDownloadGate(
    private val freeBytes: () -> Long,
    private val elapsedMs: () -> Long,
    private val wallMs: () -> Long,
    /** Since when it hasn't fitted, or its last try since then; outlives the process. */
    private val loadTightAt: () -> Long?,
    private val saveTightAt: (Long?) -> Unit,
) {
  private var retry: OtaDownloadRetry? = null

  fun fits(sizeBytes: Long): Boolean = fits(sizeBytes, free())

  /** Whether an automatic download of [versionCode] waits after a broken one. Another version starts over. */
  fun paused(versionCode: Long): Boolean = retry?.let { it.versionCode == versionCode && elapsedMs() < it.nextAtElapsedMs } ?: false

  /** Asked right before the download; null lets it go ahead. */
  fun refusal(sizeBytes: Long, manual: Boolean): OtaError? {
    val free = free()
    if (fits(sizeBytes, free)) {
      if (free > 0L && loadTightAt() != null) saveTightAt(null)
      return null
    }
    val now = wallMs()
    val since = loadTightAt()
    if (since == null) saveTightAt(now)
    // A clock that was set back counts as a day gone by: rather one try too many than none.
    if (manual || since == null || now - since in 0L until OtaConstants.TIGHT_TRY_MS) return OtaError.NO_SPACE
    saveTightAt(now)
    return null
  }

  /** The download broke off. For want of space it needs no pause: [refusal] holds the next one back until there is some. */
  fun failed(versionCode: Long, sizeBytes: Long, manual: Boolean): OtaError {
    if (!fits(sizeBytes)) return OtaError.NO_SPACE
    if (!manual) {
      val now = elapsedMs()
      val previous = retry?.takeIf { it.versionCode == versionCode && now - it.nextAtElapsedMs <= FORGET_MS }
      val failures = 1 + (previous?.failures ?: 0)
      retry = OtaDownloadRetry(versionCode, failures, now + pauseMs(failures))
    }
    return OtaError.DOWNLOAD
  }

  fun downloaded() { retry = null }

  private fun free(): Long = runCatching(freeBytes).getOrDefault(0L)

  companion object {
    private const val MINUTE_MS = 60_000L
    /** So long after the last pause a broken download is the first again: one bad night doesn't cost the next. */
    private const val FORGET_MS = 6 * 60 * MINUTE_MS
    private val PAUSE_MS = listOf(15 * MINUTE_MS, 30 * MINUTE_MS, 60 * MINUTE_MS, 6 * 60 * MINUTE_MS)

    fun pauseMs(failures: Int): Long = PAUSE_MS[(failures - 1).coerceIn(0, PAUSE_MS.lastIndex)]

    fun neededBytes(sizeBytes: Long): Long = OtaConstants.APK_COPIES * sizeBytes + OtaConstants.SPARE_BYTES

    /** [free] 0 or less: not known. */
    fun fits(sizeBytes: Long, free: Long): Boolean = free <= 0L || free >= neededBytes(sizeBytes)
  }
}
