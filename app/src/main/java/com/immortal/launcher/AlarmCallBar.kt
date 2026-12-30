/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What the ring page says about the call going on under it. The name is shown as on every call screen. */
internal object AlarmCall {
  /** Longer names are cut here, so the microphone is always named within two lines. */
  const val MAX_WHO = 20

  fun line(call: ActiveCall): String = when {
    !call.phase.beforeAnswer -> "Call with ${who(call)} continues, microphone ${if (call.micOn) "on" else "off"}"
    call.direction == CallDirection.INCOMING -> "${who(call)} is calling"
    else -> "Calling ${who(call)}, microphone off"
  }

  /** A critical alert covers the ring page and the call page alike, so it says the same; null without a call. */
  fun overAlert(state: CallState): String? = state.call?.let(::line)

  fun button(call: ActiveCall): String = when {
    !call.phase.beforeAnswer -> "Hang up"
    call.direction == CallDirection.INCOMING -> "Decline"
    else -> "Cancel"
  }

  private fun who(call: ActiveCall): String {
    val others = call.members.size - 1
    val more = if (others > 0) " and $others more" else ""
    val room = MAX_WHO - more.length
    val name = call.peer.name
    return (if (name.length > room) name.take(room - 1).trimEnd() + "…" else name) + more
  }
}

/** Sizes of the ring page. Only the turned Mini has to give something up for [AlarmCallBar]; the buttons never do. */
internal object AlarmRingLayout {
  data class Sizes(val clock: Float, val labelLines: Int, val notes: Int)

  fun of(layout: LayoutClass, inCall: Boolean): Sizes =
      if (inCall && layout.compactLandscape) Sizes(clock = 84f, labelLines = 1, notes = 1)
      else Sizes(clock = 112f, labelLines = if (inCall) 2 else Int.MAX_VALUE, notes = RingNotes.MAX_SHOWN)

  const val BAR = CallsCompactLayout.ALARM_BAR
  const val BAR_LINE = 30f
  /** Upright the Mini has 500 dp beside the button for the whole line. */
  fun barText(layout: LayoutClass): Float = if (layout.compactPortrait) 22f else 26f
}

/** Stays for as long as the call does: whoever stands here must know that the room is being heard. */
@Composable
internal fun AlarmCallBar(call: ActiveCall) {
  Row(Modifier.fillMaxWidth().height(AlarmRingLayout.BAR.dp).background(CallColors.RingBg).padding(horizontal = 24.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    CallIcon(if (call.micOn && !call.phase.beforeAnswer) "mic" else "phone", Color.White, 32.dp)
    Text(AlarmCall.line(call), color = Color.White, fontSize = AlarmRingLayout.barText(currentLayoutClass()).sp,
        lineHeight = AlarmRingLayout.BAR_LINE.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f))
    CallPill(AlarmCall.button(call), Calling::hangUp, style = CallButtonStyle.BAD, size = CallButtonSize.SM)
  }
}
