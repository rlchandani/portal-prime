/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** What Tools › Alarm offers for one repeating alarm: skip the ring at [atMs], or undo the skip that [skipped] names. */
internal data class AlarmSkipChoice(val alarm: MoreAlarms.Alarm, val atMs: Long?, val skipped: String?, val sunrise: String?) {
  companion object {
    /** Null when there is nothing to offer: switched off in Settings, off, one-time, or not read yet as it is now. Pure. */
    fun of(f: AlarmWords.Facts?, alarm: MoreAlarms.Alarm): AlarmSkipChoice? {
      if (f == null || !f.skipOn || !alarm.config.enabled || alarm.config.days.isEmpty()) return null
      val upcoming = f.upcoming.firstOrNull { it.alarm == alarm } ?: return null
      return AlarmSkipChoice(alarm, upcoming.nextMs.takeIf { upcoming.skippedMs == null },
          AlarmWords.skipped(f, upcoming), AlarmWords.sunriseStays(f, upcoming))
    }
  }
}

/** Skip and undo as the household asks for them: each returns what to say, or null when the screen says it already. */
internal object AlarmSkipRequests {
  internal const val CHECK = "Something went wrong. Check the alarm before you rely on it."
  private const val TAG = "ImmortalAlarm"

  fun skip(context: Context, alarm: MoreAlarms.Alarm, atMs: Long): String? = try {
    when (val outcome = AlarmScheduler.skipNext(context, alarm, atMs)) {
      is AlarmSkip.Outcome.Skipped -> null
      is AlarmSkip.Outcome.Refused -> refused(outcome.why)
    }
  } catch (e: AlarmNotSavedException) {
    Log.w(TAG, "alarm ${alarm.id}: skip not saved", e)
    "Couldn’t skip it. The alarm still rings."
  }

  fun undo(context: Context, id: Int): String? = try {
    when (AlarmScheduler.undoSkip(context, id)) {
      AlarmSkip.Undone.RINGS -> null
      AlarmSkip.Undone.TOO_LATE -> "Too late to undo. The skipped time has passed."
      AlarmSkip.Undone.NOT_SKIPPED -> "It wasn’t skipped any more. The alarm rings as usual."
    }
  } catch (e: SkipNotForgottenException) {
    Log.w(TAG, "alarm $id: undo not saved", e)
    "The alarm will ring. But if the Portal restarts before then, it may be skipped again."
  }

  private fun refused(why: AlarmSkip.Refusal): String = when (why) {
    AlarmSkip.Refusal.TOO_LATE -> "Too late to skip. The alarm rings."
    AlarmSkip.Refusal.CHANGED -> "The alarm or its next time changed. Check it and try again."
    AlarmSkip.Refusal.OFF -> "This alarm is off, so there is nothing to skip."
    AlarmSkip.Refusal.ONE_TIME -> "Only a repeating alarm can be skipped. Turn this one off instead."
    AlarmSkip.Refusal.SWITCHED_OFF -> "Skipping was turned off in Settings. The alarm rings."
  }
}

/** Both run off the main thread, one at a time with the panel's other changes. */
internal fun EverydayOperations.skipNext(context: Context, alarm: MoreAlarms.Alarm, atMs: Long) =
    run(AlarmSkipRequests.CHECK, task = { AlarmSkipRequests.skip(context, alarm, atMs) }) { error = it }

internal fun EverydayOperations.undoSkip(context: Context, id: Int) =
    run(AlarmSkipRequests.CHECK, task = { AlarmSkipRequests.undo(context, id) }) { error = it }

/** "Skip next", among an alarm's other buttons; nothing when it can't be skipped or is already. */
@Composable
internal fun SkipNextButton(choice: AlarmSkipChoice?, enabled: Boolean, onSkip: (Long) -> Unit) {
  val atMs = choice?.atMs ?: return
  ToolsButton("Skip next", enabled = enabled) { onSkip(atMs) }
}

/** "Skipped Wed 07:00" with Undo, and the sunrise light that still comes on; nothing when no ring is skipped. */
@Composable
internal fun SkippedRing(choice: AlarmSkipChoice?, enabled: Boolean, onUndo: () -> Unit) {
  val skipped = choice?.skipped ?: return
  EverydayActions {
    ToolsText(skipped)
    ToolsButton("Undo", enabled = enabled, onClick = onUndo)
  }
  choice.sunrise?.let { ToolsText(it, secondary = true, modifier = Modifier.padding(top = 8.dp)) }
}
