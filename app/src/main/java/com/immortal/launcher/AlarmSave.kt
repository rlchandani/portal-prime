/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.io.File
import java.io.IOException

/** The disk refused an alarm; the old one is still saved. */
internal class AlarmNotSavedException : IOException("alarm not saved")

/** The saved alarms (or the sunrise light) can't be read, so a change would have replaced them. Nothing was written. */
internal class AlarmsUnreadableException(cause: Throwable? = null) : IOException("alarms can't be read; nothing saved over them", cause)

/**
 * Whether alarms [ids] may be lost if [name], which can't be told, is saved over: one of them is armed, or [readsEmpty]
 * while the file on the disk is whole (a single failed read; the next app start reads it again). False before the first
 * save, and for a file cut off or [UnreadableFiles.damagedForGood] with nothing armed: there is nothing left to lose.
 */
internal fun alarmsAtStake(context: Context, name: String, ids: IntRange, readsEmpty: Boolean): Boolean {
  if (AlarmLedgerStore.load(context).armed.keys.any { it in ids }) return true
  val file = context.dataDir?.let { File(it, "shared_prefs/$name.xml") }
  if (!readsEmpty || file == null) return false
  if (File(file.path + ".bak").exists()) return true
  return file.exists() && runCatching { "</map>" in file.readText() }.getOrDefault(true) &&
      !UnreadableFiles.damagedForGood(context, name)
}

/**
 * Settings files that are whole but read as empty: either one read failed, or Android can't make sense of the text. Only
 * a restart tells which. The first time, the file is copied aside; when the very same file still reads as empty in a later
 * start of the app, it is damaged for good and may be replaced. The copy stays.
 */
internal object UnreadableFiles {
  private const val TAG = "ImmortalAlarm"
  /** Copied by this process, so not yet read again after a restart. */
  private val copiedNow = mutableSetOf<String>()

  /** Call it only while [name] reads as empty. */
  fun damagedForGood(context: Context, name: String): Boolean = synchronized(copiedNow) {
    runCatching {
      val file = file(context, name)
      val copy = copy(context, name)
      if (same(file, copy)) copy.path !in copiedNow
      else {
        copy.parentFile?.mkdirs()
        copiedNow += copy.path
        file.copyTo(copy, overwrite = true)
        false
      }
    }.onFailure { Log.w(TAG, "$name reads as empty and can't be copied aside", it) }.getOrDefault(false)
  }

  /** At the end of a start: a file copied aside that can be read after all is good, and its copy proves nothing. */
  fun forgetGood(context: Context, name: String) {
    synchronized(copiedNow) {
      runCatching {
        val copy = copy(context, name)
        if (same(file(context, name), copy) &&
            context.getSharedPreferences(name, Context.MODE_PRIVATE).all.isNotEmpty()) copy.delete()
      }.onFailure { Log.w(TAG, "$name can't be compared with its copy", it) }
    }
  }

  fun copy(context: Context, name: String) = File(context.dataDir, "unreadable_settings/$name.xml")

  private fun file(context: Context, name: String) = File(context.dataDir, "shared_prefs/$name.xml")

  private fun same(file: File, copy: File) =
      copy.exists() && copy.length() == file.length() && copy.readBytes().contentEquals(file.readBytes())

  internal fun restartForTest() = synchronized(copiedNow) { copiedNow.clear() }
}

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
