/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import kotlin.math.abs

/**
 * One planned run of a scene: its time by the wall clock and by the clock since start, and the start of the Portal the
 * latter counts from ([SceneAlarmNotes.UNKNOWN_BOOT]: not known).
 */
internal data class ScenePlan(val atMs: Long, val realMs: Long, val boot: Int) {
  /**
   * The same run as [other], though a small correction of the clock may have moved its real time a little. Moved by
   * more, the clock was set back and the day's time comes a second time.
   */
  fun sameRun(other: ScenePlan): Boolean = atMs == other.atMs && abs(realMs - other.realMs) <= RemoteScenes.LATE_MS
}

/** What AlarmManager can't be asked: the run each scene's alarm is for, and the run each scene had last. */
internal object SceneAlarmNotes {
  internal const val PREFS = "hearthpane_scene_alarms"
  const val UNKNOWN_BOOT = -1
  private const val ARMED = "armed:"
  private const val RAN = "ran:"

  fun boot(c: Context): Int =
      runCatching { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, UNKNOWN_BOOT) }.getOrDefault(UNKNOWN_BOOT)

  fun armed(c: Context, id: String): ScenePlan? = read(c, ARMED + id)
  fun ran(c: Context, id: String): ScenePlan? = read(c, RAN + id)
  fun noteArmed(c: Context, id: String, plan: ScenePlan) = write(c, ARMED + id, plan)
  fun noteRan(c: Context, id: String, plan: ScenePlan) = write(c, RAN + id, plan)

  /**
   * A new list is saved, with the scenes in [ids], and every alarm is made anew. Those in [unchanged] keep what they
   * were armed for, so one held back still comes; the others start afresh. All keep what they ran last.
   */
  fun forNewList(c: Context, ids: Set<String>, unchanged: Set<String>) {
    val saved = prefs(c)
    val gone = saved.all.keys.filter { if (it.startsWith(ARMED)) it.removePrefix(ARMED) !in unchanged else it.removePrefix(RAN) !in ids }
    saved.edit().apply { gone.forEach { remove(it) } }.apply()
  }

  private fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  private fun read(c: Context, key: String): ScenePlan? {
    val parts = prefs(c).getString(key, null)?.split(',') ?: return null
    return ScenePlan(parts.getOrNull(0)?.toLongOrNull() ?: return null, parts.getOrNull(1)?.toLongOrNull() ?: return null,
        parts.getOrNull(2)?.toIntOrNull() ?: return null)
  }

  private fun write(c: Context, key: String, plan: ScenePlan) =
      prefs(c).edit().putString(key, "${plan.atMs},${plan.realMs},${plan.boot}").apply()
}
