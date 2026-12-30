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
import android.os.Handler
import android.os.Looper
import android.util.Log

/** Re-asserts our screensaver settings after a reboot. */
class BootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
      SettingsGuard.reaffirmAdb(context)
      SettingsGuard.reaffirmScreensaver(context)
      // The app's start does these four too; what they take here is logged as `boot_again`.
      val again = StartupStepTimes(System::nanoTime)
      // Alarms don't survive a reboot: re-arm the overnight window and apply it now.
      again.time("Overnight") { SleepScheduler.applyOvernightNow(context) }
      // Likewise re-arm the ambient chime alarms.
      again.time(StartupStepTimes.CHIMES) { ChimeScheduler.reschedule(context) }
      // Re-arm the alarm clock, the sunrise light and any snooze, and report what was missed while the Portal was off.
      again.time("Alarms") { AlarmScheduler.recover(context) }
      // Kitchen alarms also disappear on reboot; as at the app's start, one due up to ten minutes ago still rings.
      again.time("Timers") { TimerConfig.rearmAll(context) }
      Log.i(StartupTimes.TAG, "boot_again ${again.line()}")
      // Picture routines: re-arm the next start/auto-close alarm (and resume a run in progress).
      runCatching { RoutinesFeature.reschedule(context) }
      // Re-open the WiFi fleet channel after the reboot (the whole point of an
      // in-app agent: it comes back without USB, unlike adb-over-WiFi here).
      FleetAgentService.ensureRunning(context)
      // Reconnect the Home Assistant MQTT publisher (no-op unless configured).
      MqttService.sync(context)
      // (Re)launch apps that can't restart themselves (e.g. the MA/Sendspin player,
      // which has no boot receiver). Wait a few seconds first so WiFi is up for their
      // first connect, then return Home unless the user chose to stay in a startup app.
      // Keep the receiver alive across the delays with goAsync().
      if (BootLaunch.packages(context).isNotEmpty()) {
        val pending = goAsync()
        val h = Handler(Looper.getMainLooper())
        var launched = 0
        h.postDelayed(
            { launched = runCatching { BootLaunch.launchAll(context) }.getOrDefault(0) },
            BOOT_LAUNCH_DELAY_MS)
        h.postDelayed(
            {
              runCatching {
                // A start-up app may have opened over an alarm that came back after the reboot.
                ScreenOwner.reclaim(context)
                BootLaunch.finishStartup(
                    stayInApp = runCatching { ImmortalSettings.load(context).stayInStartupApp }
                        .getOrDefault(false),
                    launched = launched,
                    returnHome = {
                      context.startActivity(
                          Intent(Intent.ACTION_MAIN)
                              .addCategory(Intent.CATEGORY_HOME)
                              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    },
                    finish = { pending.finish() })
              }
            },
            BOOT_HOME_DELAY_MS)
      }
    }
  }

  private companion object {
    const val BOOT_LAUNCH_DELAY_MS = 5000L
    const val BOOT_HOME_DELAY_MS = 9000L
  }
}
