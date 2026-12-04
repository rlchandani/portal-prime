/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
