/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import org.json.JSONObject

/**
 * "Wave for next photo" used to be a household setting, so turning it on in one room opened the camera in every room.
 * It is per Portal now. A Portal whose saved sync ledger says another room switched it on turns its own camera off,
 * once: the ledger forgets the setting right after. A backup from that time counts the same when it is
 * restored. A room that chose it keeps it, and nothing here ever turns it on.
 */
internal object WaveCameraSettle {
  private const val KEY = "screensaver.gestureWave"

  fun run(context: Context) {
    runCatching {
      val prefs = context.getSharedPreferences(SettingsSyncStore.PREFS, Context.MODE_PRIVATE)
      val ledgers = listOf(SettingsSyncStore.KEY, SettingsSyncStore.RESTORING).mapNotNull { prefs.getString(it, null) }
      if (ledgers.isEmpty()) return
      val me = RemoteCompanionStore.id(context)
      if (ledgers.none { turnedOnElsewhere(it, me) }) return
      if (!ScreensaverConfig.load(context).gestureWave) return
      ScreensaverConfig.setGestureWave(context, false)
      Log.i("HearthpaneSettingsSync", "photo wave was turned on by another Portal; camera off here")
    }.onFailure { Log.w("HearthpaneSettingsSync", "photo wave origin unreadable", it) }
  }

  /** Pure: [ledgerJson]'s record for the wave is on and was written by a Portal other than [selfId]. */
  fun turnedOnElsewhere(ledgerJson: String, selfId: String?): Boolean {
    val records = runCatching { JSONObject(ledgerJson).optJSONArray("records") }.getOrNull() ?: return false
    return (0 until records.length()).mapNotNull { SettingsSyncWire.parseRecord(records.optJSONObject(it)) }
        .any { it.key == KEY && it.value == true && it.version.device != selfId }
  }
}
