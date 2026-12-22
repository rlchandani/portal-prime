/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent

/**
 * Screensaver settings applied while a frame is up (Settings, the companion, the fleet API). The frame read its
 * settings once, so a new source, mode, interval or face never showed and keep-screen-on stayed as it started
 * (found 2026-12-05). The frame re-applies keep-screen-on and rebuilds only when [needsRebuild] says so.
 */
internal object ScreensaverSettingsChanges {
  const val ACTION = "com.immortal.launcher.SCREENSAVER_SETTINGS_CHANGED"

  fun notifyApplied(context: Context, appliedKeys: Collection<String>): Boolean {
    if (appliedKeys.isEmpty()) return false
    return runCatching { context.sendBroadcast(Intent(ACTION).setPackage(context.packageName)); true }.getOrDefault(false)
  }

  /**
   * True when something the running frame can't apply live changed. Live already: the calendar card, the photo place, the night
   * clock controls ([NightSettingsChanges]), power/sleep behaviour (keep-screen-on is re-applied, the scheduler reads
   * its own). A repeated push of the same settings never rebuilds.
   */
  fun needsRebuild(started: ScreensaverConfig.Settings, fresh: ScreensaverConfig.Settings): Boolean =
      started.copy(
          enabled = fresh.enabled, photoPlace = fresh.photoPlace,
          calendarUrl = fresh.calendarUrl, calendarRange = fresh.calendarRange, calendarEnabled = fresh.calendarEnabled,
          calendarSize = fresh.calendarSize, calendarSide = fresh.calendarSide,
          darkRoomClock = fresh.darkRoomClock, darkRoomLux = fresh.darkRoomLux,
          nightClockBrightness = fresh.nightClockBrightness, nightClockTone = fresh.nightClockTone,
          presenceMode = fresh.presenceMode, batterySaver = fresh.batterySaver, idleSleepMin = fresh.idleSleepMin,
          sleepTimerEnabled = fresh.sleepTimerEnabled, sleepTimerMin = fresh.sleepTimerMin,
          pauseAudioOnSleep = fresh.pauseAudioOnSleep, closeAppOnSleep = fresh.closeAppOnSleep,
          dismissAppComponent = fresh.dismissAppComponent, dismissHaDashboard = fresh.dismissHaDashboard,
      ) != fresh
}
