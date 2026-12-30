/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.unit.lerp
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Home "Calls" widget, design A3 (owner pick 2026-12-02; mock scratch-tmp/call-widget-mocks/option-a3*):
 * a row of up to four rooms as faces (tap to call, a red badge for an unseen missed call), a
 * "+N more" tile once there are more rooms than fit, and one smart line at the bottom only when there
 * is something to act on (an unseen video message → Play, else an unseen missed call → Call back).
 * With nothing new the line is gone and the faces grow into its space. Recents live behind "Open".
 * [refreshPresence] false (the "Add a widget" preview) asks the house for no fresh hellos.
 */
@Composable
internal fun CallsHomeWidget(modifier: Modifier = Modifier, refreshPresence: Boolean = true) {
  val context = LocalContext.current
  val peers by CallingStore.peers.collectAsState()
  val history by CallingStore.history.collectAsState()
  // Presence ages out without a new hello. Like Tools › Intercom: ask the house for fresh hellos each
  // time Home comes to the front (rate-limited by Calling), and re-evaluate presence only while it is.
  val pageActive = LocalApprovedLauncherPageActive.current
  var now by remember { mutableLongStateOf(Calling.now()) }
  LaunchedEffect(pageActive) {
    // A picker preview ([refreshPresence] false) shows the presence Home already knows.
    if (pageActive && refreshPresence) Calling.refreshPresence(context)
    while (pageActive) { now = Calling.now(); delay(PRESENCE_TICK_MS) }
  }
  val use24 = rememberUse24HourClock()
  val today = rememberWallClockDay(running = pageActive).value.index
  LaunchedEffect(Unit) { CallMessageStore.ensureLoadedOffMain(context) }
  val messages by CallMessageStore.messages.collectAsState()
  val missed = remember(history) { CallHistory.latestUnseenMissed(history) }
  val message = remember(messages) { CallInbox.latestUnseen(messages) }
  val missedBy = remember(history) { CallsHomeLayout.unseenMissedByPeer(history) }
  val sorted = remember(peers) { CallPeers.forHome(peers, Int.MAX_VALUE) }
  val online = CallsHomeLayout.onlineCount(sorted.map { CallPolicy.presence(it, now) })
  val hasLine = message != null || missed != null
  // The faces, their type and spacing scale with the card (Home UX #2, HomeWidgetScale).
  BoxWithConstraints(modifier) {
    val scale = HomeWidgetScale.of(maxWidth.value, maxHeight.value)
    ImmortalWidgetShell(title = CallsHomeLayout.title(online, sorted.size), openPage = "calls", modifier = Modifier.fillMaxSize(),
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
            val withLine = CallsHomeLayout.faceMetrics(scale, maxWidth.value, maxHeight.value, shown, true)
            val alone = CallsHomeLayout.faceMetrics(scale, maxWidth.value, maxHeight.value, shown, false)
            val metrics = if (hasLine) withLine else alone
            // With nothing new to act on, the faces take the smart line's space (design A1). Only that change
            // animates: a resize (Customize shrinks every card) snaps. Animating to the size-derived target ran a
            // 260 ms relayout on every resize — +9 frames, +17% CPU entering Customize (benchmarked 2026-12-04).
            val lineShare by animateFloatAsState(if (hasLine) 1f else 0f, tween(LINE_MS), label = "line")
            val avatar = lerp(alone.avatar.dp, withLine.avatar.dp, lineShare)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
              sorted.take(slots.faces).forEach { peer ->
                Face(peer, CallPolicy.presence(peer, now), missedBy[peer.id] ?: 0, avatar, metrics)
              }
              if (slots.overflow > 0) MoreTile(sorted.drop(slots.faces), slots.overflow, avatar, metrics)
            }
          }
        }
      }
      AnimatedVisibility(visible = hasLine, enter = expandVertically(tween(LINE_MS)) + fadeIn(tween(LINE_MS)),
          exit = shrinkVertically(tween(LINE_MS)) + fadeOut(tween(LINE_MS))) {
        when {
          message != null -> SmartLine(icon = "play", iconTint = ApprovedHomePalette.Text, name = message.fromName,
              what = "New message", time = CallDayLabel.text(message.atMs, today, use24), action = "Play", scale = scale) {
            CallingStore.markSeen(context); CallMessages.play(context, message.id)
          }
          missed != null -> SmartLine(icon = "phone", iconTint = MISSED_RED, name = missed.peerName,
              what = null, time = CallDayLabel.text(missed.atMs, today, use24), action = "Call back", scale = scale) {
            CallingStore.markSeen(context); Calling.dialFromTap(context, missed.peerId, CallKind.CALL, video = true)
          }
        }
      }
    }
  }
}

@Composable
private fun Face(peer: CallPeer, presence: CallPresence, missed: Int, avatar: Dp, metrics: CallsHomeLayout.FaceMetrics) {
  val context = LocalContext.current
  val offline = presence == CallPresence.OFFLINE
  Column(Modifier.width(metrics.column.dp).callClick("Call ${peer.name}", true) { Calling.dialFromTap(context, peer.id, CallKind.CALL, video = true) }
      .padding(vertical = metrics.pad.dp), horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(metrics.gap.dp)) {
    Box {
      // An offline room's tile is quieter than the ones you can reach now.
      Box(if (offline) Modifier.alpha(OFFLINE_ALPHA) else Modifier) {
        CallRoomAvatar(peer.name, avatar, presence, ring = ApprovedHomePalette.Card, radiusPercent = FACE_RADIUS_PCT,
            initialsShare = FACE_INITIALS_SHARE, dotShare = FACE_DOT_SHARE)
      }
      if (missed > 0) MissedBadge(missed, metrics.badge.dp, Modifier.align(Alignment.TopEnd)
          .offset(x = (metrics.badge * BADGE_OVERHANG).dp, y = (-metrics.badge * BADGE_OVERHANG).dp))
    }
    FaceLabels(peer.name, if (missed > 0) "Missed" else presence.label, statusColor(presence, missed), metrics)
  }
}

@Composable
private fun FaceLabels(name: String, status: String, statusColor: Color, metrics: CallsHomeLayout.FaceMetrics) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(name, color = ApprovedHomePalette.Text, fontSize = metrics.name.sp, lineHeight = (metrics.name * CallsHomeLayout.LINE).sp,
        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    Text(status, color = statusColor, fontSize = metrics.status.sp, lineHeight = (metrics.status * CallsHomeLayout.LINE).sp,
        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
  }
}

/** Missed in red, a reachable room in its presence green, anything else quiet. */
@Composable
private fun statusColor(presence: CallPresence, missed: Int): Color = when {
  missed > 0 -> MISSED_RED
  presence == CallPresence.AVAILABLE -> CallColors.presence(presence)
  else -> ApprovedHomePalette.Secondary
}

/** The fourth slot once there are more rooms than fit: their initials in a 2 x 2 cluster, "+N more". */
@Composable
private fun MoreTile(rest: List<CallPeer>, more: Int, avatar: Dp, metrics: CallsHomeLayout.FaceMetrics) {
  val context = LocalContext.current
  Column(Modifier.width(metrics.column.dp).callClick("See all $more more rooms", true) { CallsActivity.open(context) }
      .padding(vertical = metrics.pad.dp), horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(metrics.gap.dp)) {
    val inner = avatar * 0.06f
    Box(Modifier.size(avatar).background(Color(0xFF34373D), RoundedCornerShape(percent = FACE_RADIUS_PCT)).padding(avatar * 0.12f)) {
      val mini = (avatar - avatar * 0.24f - inner) / 2
      Column(verticalArrangement = Arrangement.spacedBy(inner)) {
        rest.take(4).chunked(2).forEachIndexed { row, pair ->
          Row(horizontalArrangement = Arrangement.spacedBy(inner)) {
            pair.forEachIndexed { col, p ->
              val extra = more - 3
              if (row == 1 && col == 1 && extra > 0) PlusMini("+$extra", mini) else CallRoomAvatar(p.name, mini)
            }
          }
        }
      }
    }
    FaceLabels("$more more", "See all", ApprovedHomePalette.Secondary, metrics)
  }
}

@Composable
private fun PlusMini(text: String, size: Dp) {
  Box(Modifier.size(size).background(Color(0xFF4A4E55), RoundedCornerShape(percent = 28)), contentAlignment = Alignment.Center) {
    Text(text, color = ApprovedHomePalette.Text, fontSize = (size.value * 0.36f).sp, fontWeight = FontWeight.SemiBold)
  }
}

@Composable
private fun MissedBadge(count: Int, size: Dp, modifier: Modifier) {
  Box(modifier.widthIn(min = size).height(size).background(ApprovedHomePalette.Card, CircleShape).padding(size * 0.1f)
      .background(MISSED_RED, CircleShape).padding(horizontal = size * 0.2f), contentAlignment = Alignment.Center) {
    Text(if (count > 9) "9+" else "$count", color = Color.White, fontSize = (size.value * 0.5f).sp, fontWeight = FontWeight.Bold)
  }
}

/** The one line at the bottom of the card: who, [what] and when, and the single thing to do about it. */
@Composable
private fun SmartLine(icon: String, iconTint: Color, name: String, what: String?, time: String, action: String, scale: Float,
    onAction: () -> Unit) {
  Column {
    Spacer(Modifier.height((10 * scale).dp))
    Row(Modifier.fillMaxWidth().background(Color(0x33000000), RoundedCornerShape((24 * scale).dp))
        .padding(start = (20 * scale).dp, end = (10 * scale).dp, top = (8 * scale).dp, bottom = (8 * scale).dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((12 * scale).dp)) {
      CallIcon(icon, iconTint, (24 * scale).dp)
      SmartLineWords(name, what, time, scale, Modifier.weight(1f))
      CallPill(action, onAction, icon = if (action == "Play") "play" else "phone", style = CallButtonStyle.OK, size = CallButtonSize.SM)
    }
  }
}

/** The name and "New message · Sunday 2:14 PM" in the form that fits ([CallsHomeLayout.lineForm]); always read out whole. */
@Composable
private fun SmartLineWords(name: String, what: String?, time: String, scale: Float, modifier: Modifier) {
  val full = if (what == null) time else "$what · $time"
  val size = (21 * scale).sp
  val gap = (12 * scale).dp
  val measurer = rememberTextMeasurer()
  val style = LocalTextStyle.current.merge(TextStyle(fontSize = size))
  val density = LocalDensity.current
  val (fullPx, timePx) = remember(full, time, measurer, style, density) {
    listOf(full, time).map { measurer.measure("· $it", style, softWrap = false, maxLines = 1).size.width }
  }
  BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
    val form = CallsHomeLayout.lineForm(constraints.maxWidth, with(density) { gap.roundToPx() }, fullPx, timePx)
    val shown = if (form.timeOnly) time else full
    val spoken = Modifier.semantics { contentDescription = full }
    if (form.stacked) Column {
      SmartLineName(name, scale, Modifier)
      Text(shown, color = ApprovedHomePalette.Secondary, fontSize = size, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = spoken)
    } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
      SmartLineName(name, scale, Modifier.weight(1f, fill = false))
      Text("· $shown", color = ApprovedHomePalette.Secondary, fontSize = size, maxLines = 1, overflow = TextOverflow.Ellipsis,
          modifier = spoken.weight(1f))
    }
  }
}

@Composable
private fun SmartLineName(name: String, scale: Float, modifier: Modifier) =
    Text(name, color = ApprovedHomePalette.Text, fontSize = (23 * scale).sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        overflow = TextOverflow.Ellipsis, modifier = modifier)

/** The widget's pure rules, unit-tested (CallsHomeLayoutTest). */
internal object CallsHomeLayout {
  data class Slots(val faces: Int, val overflow: Int)

  /** Up to [max] faces; past that, [max] - 1 faces and the overflow tile counting everyone else. */
  fun slots(rooms: Int, max: Int): Slots = if (rooms <= max) Slots(rooms, 0) else Slots(max - 1, rooms - (max - 1))

  fun onlineCount(presences: List<CallPresence>): Int = presences.count { it != CallPresence.OFFLINE }

  /** "Calls", or "Calls · 3 online" once there is anyone to be online. */
  fun title(online: Int, rooms: Int): String = if (rooms == 0) "Calls" else "Calls · $online online"

  /** How the smart line shows its words: the name and the rest on two lines, and without "New message". */
  data class LineForm(val stacked: Boolean, val timeOnly: Boolean)

  /**
   * The day must be readable. Beside the name the words get half of [room]; where that is too little they go under it,
   * next to a button that is as tall as two lines. "New message" goes before anything of the day or time does.
   * [full] and [time] are the widths of the words with and without it; all in one unit.
   */
  fun lineForm(room: Int, gap: Int, full: Int, time: Int): LineForm {
    val half = (room - gap) / 2
    return when {
      full <= half -> LineForm(stacked = false, timeOnly = false)
      time <= half -> LineForm(stacked = false, timeOnly = true)
      else -> LineForm(stacked = true, timeOnly = full > room)
    }
  }

  /** Unseen missed calls per room id. */
  fun unseenMissedByPeer(history: List<CallHistoryEntry>): Map<String, Int> =
      history.filter { it.missed && !it.seen }.groupingBy { it.peerId }.eachCount()

  /** One face's sizes in dp (sp for the type) at a [HomeWidgetScale]. */
  data class FaceMetrics(val avatar: Float, val name: Float, val status: Float, val gap: Float, val pad: Float,
      val column: Float, val badge: Float)

  /** Line height as a share of the font size, so [faceMetrics] knows how tall the labels are. */
  const val LINE = 1.25f
  const val AVATAR_ALONE_DP = 136f
  const val AVATAR_WITH_LINE_DP = 112f
  const val NAME_SP = 30f
  const val STATUS_SP = 22f
  const val MAX_COLUMN_DP = 190f
  private const val GAP_DP = 8f
  private const val PAD_DP = 6f
  private const val BADGE_DP = 30f
  private const val MIN_AVATAR_DP = 40f
  /** A tile leaves a fifth of its column as air between neighbours. */
  private const val AVATAR_COLUMN_SHARE = 0.8f
  /** Type follows a squeezed face down, but never below 70% of the slot's size. */
  private const val MIN_TYPE_SHARE = 0.7f

  /**
   * The approved 1x1 sizes (136 dp tiles, 30 sp names, 22 sp status) times [scale], then fitted
   * to the [contentWidth] x [contentHeight] the faces have: [columns] across, with room under each
   * tile for its two labels. The smart line's presence ([hasLine]) gives the tiles less height.
   */
  fun faceMetrics(scale: Float, contentWidth: Float, contentHeight: Float, columns: Int, hasLine: Boolean): FaceMetrics {
    val base = (if (hasLine) AVATAR_WITH_LINE_DP else AVATAR_ALONE_DP) * scale
    val column = minOf(contentWidth / columns.coerceAtLeast(1), MAX_COLUMN_DP * scale)
    val gap = GAP_DP * scale
    val pad = PAD_DP * scale
    val labels = (NAME_SP + STATUS_SP) * LINE * scale + gap + pad * 2
    val avatar = minOf(base, column * AVATAR_COLUMN_SHARE, contentHeight - labels).coerceAtLeast(MIN_AVATAR_DP)
    val type = scale * (avatar / base).coerceIn(MIN_TYPE_SHARE, 1f)
    return FaceMetrics(avatar, NAME_SP * type, STATUS_SP * type, gap, pad, column, BADGE_DP * type)
  }
}

/** Mock h2-after: a 136 dp tile with a ~34 dp corner, 48 sp initials and a ~24 dp presence dot. */
private const val FACE_RADIUS_PCT = 25
private const val FACE_INITIALS_SHARE = 48f / 136f
private const val FACE_DOT_SHARE = 24f / 136f
private const val OFFLINE_ALPHA = 0.72f
/** How far the missed badge sits past the tile's corner, as a share of its size. */
private const val BADGE_OVERHANG = 0.2f
private val MISSED_RED = Color(0xFFE5484D)
private const val MAX_FACES = 4
private const val LINE_MS = 260
private const val PRESENCE_TICK_MS = 15_000L
