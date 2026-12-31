/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log

/**
 * One log line for each answer the household waited for from YouTube or Home Assistant. The lines take numbers only, so no
 * title, name, address or id can get into them. Nothing is stored or sent. Read them with `logcat -s WaitTimes`.
 */
internal object WaitTimes {
  const val TAG = "WaitTimes"

  /** A tap on a song or on Play: until YouTube said which of the [songs] can play. */
  fun playlist(songs: Int, requests: Int, ms: Long): String = "playlist_ready songs=$songs requests=$requests ms=$ms"

  /** One request for search suggestions; [rows] = 0: YouTube had none, or refused. */
  fun suggestions(rows: Int, ms: Long): String = "suggestions_ready rows=$rows ms=$ms"

  /**
   * The day lines of one Home Assistant page: [asked] sensors of the [sensors] in the room, [answered] of them with a line.
   * [fastestMs] and [slowestMs] are of single requests; far apart, they show that Home Assistant answers one after another.
   */
  fun histories(asked: Int, sensors: Int, answered: Int, fastestMs: Long, slowestMs: Long, allMs: Long): String =
      "history_ready asked=$asked sensors=$sensors answered=$answered fastest_ms=$fastestMs slowest_ms=$slowestMs all_ms=$allMs"

  /** Never call it on the main thread. */
  fun log(line: String) { Log.i(TAG, line) }
}
