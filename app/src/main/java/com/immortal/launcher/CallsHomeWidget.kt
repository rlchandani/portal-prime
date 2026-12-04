/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.delay

/**
 * Home "Calls" widget, design A3 (owner pick 2026-12-02; mock scratch-tmp/call-widget-mocks/option-a3*):
 * a row of up to four rooms as faces (tap to call, a red badge for an unseen missed call), a
 * "+N more" tile once there are more rooms than fit, and one smart line at the bottom only when there
 * is something to act on (an unseen video message → Play, else an unseen missed call → Call back).
 * With nothing new the line is gone and the faces grow into its space. Recents live behind "Open".
 */
@Composable
internal fun CallsHomeWidget(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val peers by CallingStore.peers.collectAsState()
  val history by CallingStore.history.collectAsState()
  // Presence ages out without a new hello. Like Tools › Intercom: ask the house for fresh hellos each
  // time Home comes to the front (rate-limited by Calling), and re-evaluate presence only while it is.
  val pageActive = LocalApprovedLauncherPageActive.current
  var now by remember { mutableLongStateOf(Calling.now()) }
  LaunchedEffect(pageActive) {
    if (pageActive) Calling.refreshPresence(context)
    while (pageActive) { now = Calling.now(); delay(PRESENCE_TICK_MS) }
  }
  val use24 = rememberUse24HourClock()
  LaunchedEffect(Unit) { CallMessageStore.ensureLoadedOffMain(context) }
  val messages by CallMessageStore.messages.collectAsState()
  val missed = remember(history) { CallHistory.latestUnseenMissed(history) }
  val message = remember(messages) { CallInbox.latestUnseen(messages) }
  val missedBy = remember(history) { CallsHomeLayout.unseenMissedByPeer(history) }
  val sorted = remember(peers) { CallPeers.forHome(peers, Int.MAX_VALUE) }
  val online = CallsHomeLayout.onlineCount(sorted.map { CallPolicy.presence(it, now) })
  val hasLine = message != null || missed != null
  ImmortalWidgetShell(title = CallsHomeLayout.title(online, sorted.size), openPage = "calls", modifier = modifier,
      onOpen = { CallsActivity.open(context, recent = hasLine) }, scrollContent = false) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
      when {
        HouseholdKey.get(context) == null -> ApprovedHomeWidgetMessage("Pair this Portal in Portal Toolkit to call other rooms")
        sorted.isEmpty() -> ApprovedHomeWidgetMessage("Other Portals in this home appear here")
        else -> {
          val slots = CallsHomeLayout.slots(sorted.size, MAX_FACES)
          // Columns share the card's width by how many are shown (2 rooms get wide columns and whole
          // names), capped so a lone face does not stretch.
          val shown = slots.faces + if (slots.overflow > 0) 1 else 0
          val column = minOf(maxWidth / shown.coerceAtLeast(1), MAX_COLUMN)
          // With nothing new to act on, the faces take the smart line's space (design A1).
          val avatar by animateDpAsState(if (hasLine) AVATAR_WITH_LINE else AVATAR_ALONE, tween(LINE_MS), label = "avatar")
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
            sorted.take(slots.faces).forEach { peer ->
              Face(peer, CallPolicy.presence(peer, now), missedBy[peer.id] ?: 0, avatar, column, large = !hasLine)
            }
            if (slots.overflow > 0) MoreTile(sorted.drop(slots.faces), slots.overflow, avatar, column, large = !hasLine)
          }
        }
      }
    }
    AnimatedVisibility(visible = hasLine, enter = expandVertically(tween(LINE_MS)) + fadeIn(tween(LINE_MS)),
        exit = shrinkVertically(tween(LINE_MS)) + fadeOut(tween(LINE_MS))) {
      when {
        message != null -> SmartLine(icon = "play", iconTint = ApprovedHomePalette.Text, name = message.fromName,
            detail = "New message · ${CallsHomeLayout.shortTime(message.atMs, use24)}", action = "Play") {
          CallingStore.markSeen(context); CallMessages.play(context, message.id)
        }
        missed != null -> SmartLine(icon = "phone", iconTint = MISSED_RED, name = missed.peerName,
            detail = CallsHomeLayout.shortTime(missed.atMs, use24), action = "Call back") {
          CallingStore.markSeen(context); Calling.dial(context, missed.peerId, CallKind.CALL, video = true)
        }
      }
    }
  }
}

@Composable
private fun Face(peer: CallPeer, presence: CallPresence, missed: Int, avatar: Dp, width: Dp, large: Boolean) {
  val context = LocalContext.current
  Column(Modifier.width(width).callClick("Call ${peer.name}", true) { Calling.dial(context, peer.id, CallKind.CALL, video = true) }
      .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Box {
      CallRoomAvatar(peer.name, avatar, presence, ring = Color(0xFF1F2227))
      if (missed > 0) MissedBadge(missed, Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp))
    }
    Text(peer.name, color = ApprovedHomePalette.Text, fontSize = if (large) 26.sp else 24.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    Text(if (missed > 0) "Missed" else presence.label, color = if (missed > 0) MISSED_RED else ApprovedHomePalette.Secondary,
        fontSize = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
  }
}

/** The fourth slot once there are more rooms than fit: their initials in a 2 x 2 cluster, "+N more". */
@Composable
private fun MoreTile(rest: List<CallPeer>, more: Int, avatar: Dp, width: Dp, large: Boolean) {
  val context = LocalContext.current
  Column(Modifier.width(width).callClick("See all $more more rooms", true) { CallsActivity.open(context) }
      .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Box(Modifier.size(avatar).background(Color(0xFF34373D), RoundedCornerShape(percent = 28)).padding(avatar * 0.12f)) {
      val mini = (avatar - avatar * 0.24f - 6.dp) / 2
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rest.take(4).chunked(2).forEachIndexed { row, pair ->
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            pair.forEachIndexed { col, p ->
              val extra = more - 3
              if (row == 1 && col == 1 && extra > 0) PlusMini("+$extra", mini) else CallRoomAvatar(p.name, mini)
            }
          }
        }
      }
    }
    Text("$more more", color = ApprovedHomePalette.Text, fontSize = if (large) 26.sp else 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    Text("See all", color = ApprovedHomePalette.Secondary, fontSize = 19.sp, maxLines = 1)
  }
}

@Composable
private fun PlusMini(text: String, size: Dp) {
  Box(Modifier.size(size).background(Color(0xFF4A4E55), RoundedCornerShape(percent = 28)), contentAlignment = Alignment.Center) {
    Text(text, color = ApprovedHomePalette.Text, fontSize = (size.value * 0.36f).sp, fontWeight = FontWeight.SemiBold)
  }
}

@Composable
private fun MissedBadge(count: Int, modifier: Modifier) {
  Box(modifier.widthIn(min = 30.dp).height(30.dp).background(Color(0xFF1F2227), CircleShape).padding(3.dp)
      .background(MISSED_RED, CircleShape).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
    Text(if (count > 9) "9+" else "$count", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
  }
}

/** The one line at the bottom of the card: who, when, and the single thing to do about it. */
@Composable
private fun SmartLine(icon: String, iconTint: Color, name: String, detail: String, action: String, onAction: () -> Unit) {
  Column {
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth().background(Color(0x33000000), RoundedCornerShape(24.dp)).padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      CallIcon(icon, iconTint, 24.dp)
      Text(name, color = ApprovedHomePalette.Text, fontSize = 23.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
          overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
      Text("· $detail", color = ApprovedHomePalette.Secondary, fontSize = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f))
      CallPill(action, onAction, icon = if (action == "Play") "play" else "phone", style = CallButtonStyle.OK, size = CallButtonSize.SM)
    }
  }
}

/** The widget's pure rules, unit-tested (CallsHomeLayoutTest). */
internal object CallsHomeLayout {
  data class Slots(val faces: Int, val overflow: Int)

  /** Up to [max] faces; past that, [max] - 1 faces and the overflow tile counting everyone else. */
  fun slots(rooms: Int, max: Int): Slots = if (rooms <= max) Slots(rooms, 0) else Slots(max - 1, rooms - (max - 1))

  fun onlineCount(presences: List<CallPresence>): Int = presences.count { it != CallPresence.OFFLINE }

  /** "Calls", or "Calls · 3 online" once there is anyone to be online. */
  fun title(online: Int, rooms: Int): String = if (rooms == 0) "Calls" else "Calls · $online online"

  /** A call or message time in Display › Time format ("14:05" / "2:05 PM"). */
  fun shortTime(atMs: Long, use24: Boolean, timeZone: TimeZone = TimeZone.getDefault(),
      locale: Locale = Locale.getDefault()): String =
      SimpleDateFormat(if (use24) "HH:mm" else "h:mm a", locale).apply { this.timeZone = timeZone }.format(Date(atMs))

  /** Unseen missed calls per room id. */
  fun unseenMissedByPeer(history: List<CallHistoryEntry>): Map<String, Int> =
      history.filter { it.missed && !it.seen }.groupingBy { it.peerId }.eachCount()
}

private val MAX_COLUMN = 190.dp
private val AVATAR_WITH_LINE = 84.dp
private val AVATAR_ALONE = 92.dp
private val MISSED_RED = Color(0xFFE5484D)
private const val MAX_FACES = 4
private const val LINE_MS = 260
private const val PRESENCE_TICK_MS = 15_000L
