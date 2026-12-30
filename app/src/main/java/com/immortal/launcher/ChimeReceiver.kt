/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Has [ChimeCues] play what [ChimeScheduler]'s alarms are for, then re-arms them, also when a cue stayed silent. */
class ChimeReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val dueMs = intent.getLongExtra(AlarmLateness.EXTRA_DUE, 0L)
    when (intent.action) {
      ChimeScheduler.ACTION_HOURLY -> {
        ChimeCues.hourly(context, dueMs)
        ChimeScheduler.rearmHourly(context)
      }
      ChimeScheduler.ACTION_GOLDEN_SUNRISE,
      ChimeScheduler.ACTION_GOLDEN_SUNSET -> {
        ChimeCues.goldenHour(context, sunrise = intent.action == ChimeScheduler.ACTION_GOLDEN_SUNRISE, dueMs = dueMs)
        requestSunTimes(context)
      }
      ChimeScheduler.ACTION_GOLDEN_RETRY -> requestSunTimes(context)
    }
  }

  /** Shares the scheduler's one worker and keeps this receiver alive until its job finishes. */
  private fun requestSunTimes(context: Context) {
    val pending = goAsync()
    ChimeScheduler.requestGoldenHour(context) { pending.finish() }
  }
}
