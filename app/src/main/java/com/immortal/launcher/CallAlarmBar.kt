/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Ends a ring from the call page, which covers the ring's own Dismiss and Snooze. Only ever from a tap. */
internal object CallAlarm {
  const val TITLE = "Alarm ringing"
  const val STOP = "Stop alarm"
  const val SNOOZE = "Snooze ${AlarmSnooze.MINUTES} min"

  fun stop(context: Context) { AlarmRinging.dismiss(context, force = true) }
  fun snooze(context: Context, ring: AlarmRinging.Ring) { AlarmRinging.snooze(context, fallback = ring) }
}

/** Whether [CallAlarmBar] or [CallNoteBar] takes its height from the call screen now. */
@Composable
internal fun callStripShown(): Boolean = AlarmRinging.ringing.collectAsState().value != null || callNote() != null

@Composable
private fun callNote(): RingNotes.Note? {
  val notes by RingNotes.notes.collectAsState()
  val calls by CallNow.flow.collectAsState()
  return RingNotes.onCall(notes, calls.call)
}

/** A card is waiting for the call: what it would say, in one line of its own height, over neither picture nor controls. */
@Composable
internal fun CallNoteBar() {
  val context = LocalContext.current
  val ringing by AlarmRinging.ringing.collectAsState()
  val note = callNote()
  if (ringing != null || note == null) return // the alarm's strip comes first, and its own page shows the notes
  val timer = note.timerId
  Row(Modifier.fillMaxWidth().height((if (timer != null) CallsCompactLayout.ALARM_BAR else CallsCompactLayout.NOTE_BAR).dp)
      .background(CallColors.RingBg).padding(horizontal = 24.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    CallIcon("bell", Color.White, 28.dp)
    Text(note.onCall, color = Color.White, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    if (timer != null) CallPill("Stop", { SharedTimers.act(context, SharedTimerAction.STOP, timer) }, style = CallButtonStyle.PRIMARY,
        size = CallButtonSize.SM, spoken = "Stop timer")
  }
}

/** A strip above the call while an alarm rings. It takes its own room, so it covers neither Answer nor Hang up. */
@Composable
internal fun CallAlarmBar() {
  val context = LocalContext.current
  val ringing by AlarmRinging.ringing.collectAsState()
  val ring = ringing ?: return
  Row(Modifier.fillMaxWidth().height(CallsCompactLayout.ALARM_BAR.dp).background(CallColors.RingBg).padding(horizontal = 24.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    CallIcon("bell", Color.White, 32.dp)
    Text(CallAlarm.TITLE, color = Color.White, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 2, // upright, with large text, the two buttons leave one word per line
        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    CallPill(CallAlarm.SNOOZE, { CallAlarm.snooze(context, ring) }, style = CallButtonStyle.GLASS, size = CallButtonSize.SM)
    CallPill(CallAlarm.STOP, { CallAlarm.stop(context) }, style = CallButtonStyle.PRIMARY, size = CallButtonSize.SM)
  }
}
