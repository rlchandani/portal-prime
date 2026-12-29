/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.SharedPreferences
import java.io.IOException

/** The disk refused an alarm; the old one is still saved. */
internal class AlarmNotSavedException : IOException("alarm not saved")

/**
 * Writes [change] to the disk before it returns. A refused write leaves the new values in memory only, so they are put
 * back as they were and [AlarmNotSavedException] is thrown: the caller then arms nothing. Call it under the store's lock.
 */
internal fun SharedPreferences.saveAlarm(change: SharedPreferences.Editor.() -> Unit) {
  val before: Map<String, Any?> = all.toMap()
  if (edit().apply(change).commit()) return
  val refused: Map<String, Any?> = all.toMap()
  val undo = edit()
  (refused.keys + before.keys).filter { refused[it] != before[it] }.forEach { undo.restore(it, before[it]) }
  // Memory is right again at once; the disk still has the old file if this is refused too.
  undo.commit()
  throw AlarmNotSavedException()
}

/** The kinds of value the alarm settings hold; null removes the key. */
private fun SharedPreferences.Editor.restore(key: String, value: Any?) {
  when (value) {
    null -> remove(key)
    is Boolean -> putBoolean(key, value)
    is Int -> putInt(key, value)
    is String -> putString(key, value)
    is Set<*> -> putStringSet(key, value.map { it.toString() }.toSet())
    else -> error("unexpected alarm setting")
  }
}
