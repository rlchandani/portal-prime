/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** A release this Portal has seen, and for how long it has known about it. */
internal data class OtaSeen(val manifest: OtaManifest, val ageMs: Long)

/** Every release seen and not installed. [countedAtMs]: uptime (`elapsedRealtime`) up to which the ages are counted. */
internal data class OtaReleaseLog(val seen: List<OtaSeen> = emptyList(), val countedAtMs: Long? = null)

/** What to install by itself. [overdueMs]: how long the wait has been over, or null when there was none. */
internal data class OtaChoice(val manifest: OtaManifest, val overdueMs: Long?)

/** The wait as told to Settings and `/update/ota`. [next]: what installs next, [leftMs] from now (0: its wait is over). */
internal data class OtaReleaseWaitState(val days: Int, val next: OtaManifest?, val leftMs: Long) {
  val holding: Boolean get() = next != null && leftMs > 0L
}

/**
 * The wait before an automatic install ([OtaWaitConfig]). Pure; [OtaReleaseStore] keeps the log.
 *
 * Every release waits on its own, from when this Portal first saw it, and the newest one whose wait is over is
 * installed, even when newer ones are still waiting. So a release a day never starts the count again (the Portal stays
 * that many days behind), and nothing installs by itself before its own wait is over. One release per version keeps its
 * own APK on GitHub, so an older one can still be fetched.
 *
 * Ages are counted in uptime, never by the wall clock: a clock that is wrong or jumps changes nothing. Time switched off
 * can't be measured that way and isn't counted, so an install can come late, never early.
 */
internal object OtaReleaseWait {
  private const val DAY_MS = 24 * 60 * 60_000L
  /** More than four new releases a day for a week. Beyond it the oldest are kept: they are the next to install. */
  const val MAX_SEEN = 30

  /** [log] with every age counted up to [nowMs] of uptime. */
  fun counted(log: OtaReleaseLog, nowMs: Long): OtaReleaseLog {
    val last = log.countedAtMs ?: return log.copy(countedAtMs = nowMs)
    // Uptime starts again with the Portal: less than last time means at least this long since the restart.
    val passed = if (nowMs >= last) nowMs - last else nowMs
    return OtaReleaseLog(log.seen.map { it.copy(ageMs = it.ageMs + passed) }, nowMs)
  }

  /** [log] after a look at the feed, which offers [latest]. A newer release than that was withdrawn. */
  fun sighted(log: OtaReleaseLog, latest: OtaManifest, nowMs: Long): OtaReleaseLog {
    val now = counted(log, nowMs)
    // The same version with another APK is a different build: it starts its own wait.
    val known = now.seen.firstOrNull { it.manifest.versionCode == latest.versionCode && it.manifest.sha256 == latest.sha256 }
    val older = now.seen.filter { it.manifest.versionCode < latest.versionCode }.sortedBy { it.manifest.versionCode }
    return now.copy(seen = older.take(MAX_SEEN - 1) + OtaSeen(latest, known?.ageMs ?: 0L))
  }

  /**
   * The release to install by itself now, or null while all of them wait. No wait: always [latest]. [skip]: a version
   * to leave out this time.
   */
  fun choose(days: Int, latest: OtaManifest, log: OtaReleaseLog, skip: Long? = null): OtaChoice? {
    if (days <= OtaWaitConfig.NO_WAIT) return OtaChoice(latest, overdueMs = null)
    val over = log.seen.filter { it.ageMs >= waitMs(days) && it.manifest.versionCode != skip }
    val newest = over.maxByOrNull { it.manifest.versionCode } ?: return null
    // From the first wait that ended: with a release a day the newest one alone would never be pending for long.
    return OtaChoice(newest.manifest, over.maxOf { it.ageMs } - waitMs(days))
  }

  /** Null without a wait. */
  fun state(days: Int, log: OtaReleaseLog): OtaReleaseWaitState? {
    if (days <= OtaWaitConfig.NO_WAIT) return null
    val over = log.seen.filter { it.ageMs >= waitMs(days) }.maxByOrNull { it.manifest.versionCode }
    if (over != null) return OtaReleaseWaitState(days, over.manifest, 0L)
    val first = log.seen.maxByOrNull { it.ageMs } ?: return OtaReleaseWaitState(days, null, 0L)
    return OtaReleaseWaitState(days, first.manifest, waitMs(days) - first.ageMs)
  }

  /** Keeps the shown reason true when the setting changes between two runs. */
  fun reason(current: OtaWait?, wait: OtaReleaseWaitState?): OtaWait? = when {
    wait?.holding == true -> OtaWait.RELEASE_WAIT
    current == OtaWait.RELEASE_WAIT -> null
    else -> current
  }

  private fun waitMs(days: Int): Long = days * DAY_MS
}
