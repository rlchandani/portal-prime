/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import com.immortal.launcher.jarvis.wake.WakeHereCopy
import java.io.File

/**
 * Whether alarm settings that read as empty may be saved again from the ledger. A single failed read gives an empty map
 * too, though the file is good. In doubt nothing is written and what is armed rings once.
 */
internal object AlarmRepairProof {
  private const val TAG = "ImmortalAlarm"
  private val EMPTY_MAP = Regex("<map\\s*/>")

  /**
   * True when [name]'s file is there, can be read now and isn't a whole settings file (or is one that no restart makes
   * readable, [UnreadableFiles]), and the ledger is not older than it. [textDamaged]: the file opened but what it says makes no sense, which is proof enough of the first part.
   *
   * Every change writes the settings first and the ledger second, so an older ledger may not know that an alarm was
   * turned off or moved. That is kept with its alarms [ids], because the ledger's file is soon newer again.
   */
  fun holds(context: Context, name: String, ids: IntRange, textDamaged: Boolean = false): Boolean {
    val file = WakeHereCopy.prefsFile(context, name) ?: return false
    if (file.lastModified() !in 1L..AlarmLedgerStore.writtenBeforeThisStart(context)) {
      Log.w(TAG, "$name is newer than the ledger; not saved again")
      AlarmLedgerStore.edit(context) { it.doubted(ids) }
      return false
    }
    return textDamaged || (!File(file.path + ".bak").exists() && damaged(context, name, file))
  }

  /** A read error is not proof, unlike in [WakeHereCopy.intact]. */
  private fun damaged(context: Context, name: String, file: File): Boolean {
    val text = runCatching { file.readText() }
        .onFailure { Log.w(TAG, "${file.name} can't be read now; not saved again", it) }.getOrNull() ?: return false
    if ("</map>" in text) return UnreadableFiles.damagedForGood(context, name)
    return !EMPTY_MAP.containsMatchIn(text)
  }
}
