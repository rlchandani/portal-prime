/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What the Portal is doing when an automatic install is considered. */
internal data class OtaIdleSignals(
    val musicPlaying: Boolean,
    val inCall: Boolean,
    val routineOnScreen: Boolean,
    /** Time since the last touch, or null when there was none this process. */
    val sinceTouchMs: Long?,
    /** Local minute of the day, 0 until 1439. */
    val minuteOfDay: Int,
    /** Inside the user's quiet hours (Sounds settings). */
    val quietHours: Boolean,
    /** How long this update has been available without installing; with a wait set, since the wait ended. */
    val pendingForMs: Long,
    /** An alarm or the sunrise light is on, snoozed, or due within [OtaConstants.ALARM_GUARD_MS]. */
    val alarmNear: Boolean = false,
)

/** Why an automatic install is waiting. */
internal enum class OtaWait(val wire: String) {
  CALL("call"),
  ALARM("alarm"),
  ROUTINE("routine"),
  MUSIC("music"),
  RECENT_TOUCH("recent_touch"),
  INSTALL_WINDOW("install_window"),
  /** The days this Portal leaves a new release alone ([OtaReleaseWait]). */
  RELEASE_WAIT("release_wait"),
}

/**
 * Automatic installs never interrupt anyone: no call, intercom, alarm, routine, music or touch in the last
 * [OtaConstants.TOUCH_IDLE_MS], and preferably 02:00 to 05:00 or quiet hours. An update pending
 * longer than [OtaConstants.WINDOW_GRACE_MS] may install at any idle moment. "Update now" skips all of
 * this (never the integrity checks).
 */
internal object OtaIdlePolicy {
  /** Null means install now. */
  fun waitReason(s: OtaIdleSignals, manual: Boolean): OtaWait? = when {
    manual -> null
    s.alarmNear -> OtaWait.ALARM
    s.inCall -> OtaWait.CALL
    s.routineOnScreen -> OtaWait.ROUTINE
    s.musicPlaying -> OtaWait.MUSIC
    s.sinceTouchMs != null && s.sinceTouchMs < OtaConstants.TOUCH_IDLE_MS -> OtaWait.RECENT_TOUCH
    inWindow(s.minuteOfDay) || s.quietHours || s.pendingForMs >= OtaConstants.WINDOW_GRACE_MS -> null
    else -> OtaWait.INSTALL_WINDOW
  }

  /**
   * An intercom session holds an update like a call: a Portal that broadcasts (a baby monitor) plays nothing and is in
   * no call mode, and does not start again after the restart. Only one that has run for [OtaConstants.WINDOW_GRACE_MS]
   * while the update waited as long is taken for stuck. [newestSessionMs]: [LanAudioSessions.newestAgeMs].
   */
  fun intercomHolds(newestSessionMs: Long?, pendingForMs: Long): Boolean = newestSessionMs != null &&
      (newestSessionMs < OtaConstants.WINDOW_GRACE_MS || pendingForMs < OtaConstants.WINDOW_GRACE_MS)

  fun inWindow(minuteOfDay: Int): Boolean =
      minuteOfDay >= OtaConstants.WINDOW_START_MIN && minuteOfDay < OtaConstants.WINDOW_END_MIN
}

/**
 * How long an update has been waiting: from the first release newer than [installedCode]. A newer one doesn't start the
 * count again, or with a release a day [OtaConstants.WINDOW_GRACE_MS] would never be reached. Counted in uptime, as in
 * [OtaReleaseWait]: after a power cut the date can be weeks off.
 */
internal data class OtaPending(val installedCode: Long, val waitedMs: Long, val countedAtMs: Long) {
  companion object {
    /** [saved] counted up to [uptimeMs], or a new count after an install. */
    fun at(saved: OtaPending?, installedCode: Long, uptimeMs: Long): OtaPending {
      if (saved == null || saved.installedCode != installedCode) return OtaPending(installedCode, 0L, uptimeMs)
      // Less than last time: the Portal restarted, at least this long ago.
      val passed = if (uptimeMs >= saved.countedAtMs) uptimeMs - saved.countedAtMs else uptimeMs
      return OtaPending(installedCode, saved.waitedMs + passed, uptimeMs)
    }
  }
}

internal object OtaSchedule {
  /** Fetch at the first tick after start, then every [OtaConstants.CHECK_INTERVAL_MS] (sooner after a failure). */
  fun fetchDue(lastFetchElapsedMs: Long?, lastFetchFailed: Boolean, nowElapsedMs: Long): Boolean {
    if (lastFetchElapsedMs == null) return true
    val interval = if (lastFetchFailed) OtaConstants.FAILED_CHECK_RETRY_MS else OtaConstants.CHECK_INTERVAL_MS
    return nowElapsedMs - lastFetchElapsedMs >= interval
  }
}
