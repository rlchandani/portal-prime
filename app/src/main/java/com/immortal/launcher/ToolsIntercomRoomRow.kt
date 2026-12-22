/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.theme.LocalApprovedPalette

/** One household Portal in Intercom's listen list: screen glyph, name, presence dot and Listen. */
@Composable
internal fun IntercomRoomRow(room: ToolsIntercomRooms.Room, active: Boolean, enabled: Boolean, onListen: () -> Unit) {
    val p = LocalApprovedPalette.current
    val online = room.presence != CallPresence.OFFLINE
    val status = if (active) "Listening" else ToolsIntercomRooms.statusLine(room)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.surface2)
        .padding(horizontal = 24.dp, vertical = 20.dp)
        .semantics(mergeDescendants = false) { contentDescription = "${room.name}, $status" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)).background(p.surface), contentAlignment = Alignment.Center) {
            ApprovedIcon("tv", Modifier.size(34.dp), if (online) p.green else p.secondary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(room.name, color = p.text, fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (online) p.green else p.secondary))
                Text(status, color = p.secondary, fontSize = 21.sp, lineHeight = 28.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
        ToolsButton(if (active) "Stop" else "Listen", primary = enabled, enabled = enabled,
            modifier = Modifier.widthIn(min = 156.dp), onClick = onListen)
    }
}

/** A room row while a listen request or session is live, or just ended (owner-approved mocks r1–r3). */
@Composable
internal fun IntercomAskRow(
    status: IntercomAskBook.Status, room: ToolsIntercomRooms.Room, nowMs: Long, link: LanLink?,
    onCancel: () -> Unit, onAskAgain: () -> Unit,
) {
  val p = LocalApprovedPalette.current
  val connected = status is IntercomAskBook.Status.Listening
  val lost = connected && link == LanLink.LOST
  val listening = connected && !lost
  val live = IntercomAskBook.sid(status) != null
  val failed = !live
  val shape = RoundedCornerShape(20.dp)
  Row(Modifier.fillMaxWidth().clip(shape)
      .background(if (listening) p.green.copy(alpha = .10f) else if (live) Color.White.copy(alpha = .06f) else p.surface2)
      .then(if (live) Modifier.border(1.5.dp, if (listening) p.green.copy(alpha = .55f) else Color.White.copy(alpha = .28f), shape) else Modifier)
      .padding(horizontal = 24.dp, vertical = 20.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    when (status) {
      is IntercomAskBook.Status.Asking -> AskCountdown(IntercomAskBook.secondsLeft(status, nowMs))
      else -> Box(Modifier.size(64.dp).clip(RoundedCornerShape(16.dp))
          .background(if (listening) p.green.copy(alpha = .16f) else p.surface), contentAlignment = Alignment.Center) {
        ApprovedIcon(if (listening) "mic" else "tv", Modifier.size(34.dp), if (listening) p.green else p.secondary)
      }
    }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(IntercomAskBook.title(status).ifBlank { room.name }, color = p.text, fontSize = 26.sp, lineHeight = 34.sp,
          fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (listening || lost || failed) Box(Modifier.size(10.dp).clip(CircleShape).background(if (listening) p.green else p.error))
        Text(when {
          lost -> LanLink.LOST.text
          listening && link == LanLink.BACK -> "${LanLink.BACK.text} " + IntercomAskBook.detail(status, nowMs)
          else -> IntercomAskBook.detail(status, nowMs)
        }, color = if (listening) p.green else p.secondary, fontSize = 21.sp,
            lineHeight = 28.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
    }
    when {
      connected -> ToolsButton("Stop", primary = true, modifier = Modifier.widthIn(min = 150.dp), onClick = onCancel)
      live -> ToolsButton("Cancel", modifier = Modifier.widthIn(min = 150.dp), onClick = onCancel)
      else -> ToolsButton(if (status is IntercomAskBook.Status.Ended) "Listen again" else "Ask again", primary = room.canListen, enabled = room.canListen,
          modifier = Modifier.widthIn(min = 150.dp), onClick = onAskAgain)
    }
  }
}

@Composable
private fun AskCountdown(seconds: Int) {
  val p = LocalApprovedPalette.current
  Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
      val stroke = 5.dp.toPx()
      val arc = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
      val topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2)
      drawArc(Color.White.copy(alpha = .14f), 0f, 360f, false, topLeft, arc, style = Stroke(stroke))
      drawArc(Color.White, -90f, 360f * seconds / 60f, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
    }
    Text("$seconds", color = p.text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
  }
}

/** The quiet explanation under the rows while a request or session is live. */
@Composable
internal fun IntercomAskNote(text: String?) {
  if (text == null) return
  val p = LocalApprovedPalette.current
  Text(text, color = p.secondary, fontSize = 21.sp, lineHeight = 30.sp,
      modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = .04f))
          .padding(horizontal = 22.dp, vertical = 18.dp))
}
