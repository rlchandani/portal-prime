/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Fires when anything (volume keys, Jarvis, Home Assistant, a phone) changes the media volume or the brightness. */
internal object DisplayLevelChanges {
  /** Longer than the gap between two steps of a drag, so an open page reads the level once it has settled. */
  const val SETTLE_MS = 500L

  fun observe(context: Context): Flow<Unit> = callbackFlow {
    val app = context.applicationContext
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) { trySend(Unit) }
    }
    listOf(Settings.System.SCREEN_BRIGHTNESS, Settings.System.SCREEN_BRIGHTNESS_MODE).forEach { key ->
      runCatching { app.contentResolver.registerContentObserver(Settings.System.getUriFor(key), false, observer) }
          .onFailure { Log.w("DisplayLevelChanges", "can't watch $key", it) }
    }
    val volume = MusicVolume(app).observe { trySend(Unit) }
    awaitClose {
      app.contentResolver.unregisterContentObserver(observer)
      volume.close()
    }
  }.conflate()
}
