/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** `msgPlayScr`: full-screen playback with play/pause, progress, Reply, Call back and Delete. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CallMessagePlayScreen(m: CallMessage, onClose: () -> Unit) {
  val context = LocalContext.current
  var made by remember(m.id) { mutableStateOf(runCatching { CallMessagePlayers.stored(context, m) }.getOrNull()) }
  val player = made
  var looking by remember(m.id) { mutableStateOf(player == null) }
  LaunchedEffect(m.id) {
    if (!looking) return@LaunchedEffect
    // The key may only need a moment, which the main thread doesn't give it; once found it is kept in memory.
    withContext(Dispatchers.IO) { runCatching { CallMessageKeys.dataKey(CallMessageStore.dir(context)) } }
    made = runCatching { CallMessagePlayers.stored(context, m) }.getOrNull()
    looking = false
  }
  var playing by remember { mutableStateOf(false) }
  var position by remember { mutableLongStateOf(0L) }
  var confirmDelete by rememberTapAgain(m.id)
  var asked by remember(m.id) { mutableStateOf(false) }
  val layout = currentLayoutClass()
  val edge = if (layout.compact) CallsCompactLayout.edge(layout).dp else 40.dp
  DisposableEffect(player) {
    val listener = object : Player.Listener {
      override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
    }
    player?.addListener(listener)
    player?.play()
    onDispose { player?.removeListener(listener); player?.release() }
  }
  LaunchedEffect(player) { while (player != null) { position = player.currentPosition; delay(POSITION_MS) } }
  BackHandler(onBack = onClose)
  val use24 = rememberUse24HourClock()
  val today = rememberWallClockDay().value
  val time = remember(m.atMs, use24, today) { CallDayLabel.text(m.atMs, today.index, use24) }
  Box(Modifier.fillMaxSize()) {
    if (player != null && !m.audioOnly) CallMessageVideo(player, Modifier.fillMaxSize())
    else Box(Modifier.fillMaxSize()) {
      CallRingBackground(m.fromName, motion = playing)
      Box(Modifier.align(Alignment.Center)) { CallRipple(320.dp, motion = playing) { CallRoomAvatar(m.fromName, 240.dp) } }
    }
    if (player == null && !looking) Box(Modifier.align(Alignment.Center).padding(top = 360.dp)) {
      CallChip("This message can’t be played on this Portal any more", "warn", CallChipTone.WARN)
    }
    Box(Modifier.align(Alignment.TopStart).padding(edge).size(88.dp).background(Color(0x73000000), CircleShape)
        .callClick("Close", true, onClose), contentAlignment = Alignment.Center) { CallIcon("x", Color.White, 38.dp) }
    Column(Modifier.align(Alignment.TopCenter).padding(top = edge + if (layout.compactPortrait) 110.dp else 0.dp)
        .background(CallColors.Bar, RoundedCornerShape(36.dp)).padding(horizontal = 30.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
      Text(m.fromName, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text("$time · ${CallMessageCopy.kind(m)}", color = Color.White.copy(alpha = 0.75f), fontSize = 24.sp, maxLines = 2,
          overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
    if (!layout.compact) Box(Modifier.align(Alignment.TopEnd).padding(edge)) { CallGlassChip(CallMessageCopy.STORED, "lock") }
    val controls = playControls(m, playing, position, confirmDelete, asked,
        onPlay = { player?.let { if (it.isPlaying) it.pause() else { if (it.playbackState == Player.STATE_ENDED) it.seekTo(0); it.play() } } },
        onReply = { onClose(); CallMessages.compose(context, CallContact(m.fromId, m.fromName)) },
        onCall = { onClose(); Calling.dialFromTap(context, m.fromId, CallKind.CALL, video = true) },
        onDelete = { if (confirmDelete) { CallMessageStore.delete(context, m.id); onClose() } else { confirmDelete = true; asked = true } })
    val bar = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(edge)
        .background(CallColors.Controls, RoundedCornerShape(48.dp)).padding(horizontal = 32.dp, vertical = 24.dp)
    if (layout.compactPortrait) Column(bar, verticalArrangement = Arrangement.spacedBy(20.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) { controls.progress(this) }
      FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
          verticalArrangement = Arrangement.spacedBy(16.dp)) { controls.actions(this) }
    } else Row(bar, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
      controls.progress(this); controls.actions(this)
    }
  }
}

private class PlayControls(val progress: @Composable RowScope.() -> Unit, val actions: @Composable RowScope.() -> Unit)

private fun playControls(m: CallMessage, playing: Boolean, position: Long, confirmDelete: Boolean, asked: Boolean,
                         onPlay: () -> Unit, onReply: () -> Unit, onCall: () -> Unit, onDelete: () -> Unit) = PlayControls(
    progress = {
      Box(Modifier.size(100.dp).background(Color.White, CircleShape).callClick(if (playing) "Pause" else "Play", true, onPlay),
          contentAlignment = Alignment.Center) { CallIcon(if (playing) "pause" else "play", Color(0xFF14161B), 44.dp) }
      Text(CallingCopy.clock(position), color = Color.White, fontSize = 24.sp)
      val share = (position.toFloat() / m.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
      Box(Modifier.weight(1f).height(12.dp).background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(50))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(share).background(Color.White, RoundedCornerShape(50)))
      }
      Text(CallingCopy.clock(m.durationMs), color = Color.White, fontSize = 24.sp)
    },
    actions = {
      if (CallMessages.canSend(CallContact(m.fromId, m.fromName)))
        CallPill("Reply", onReply, icon = "msg", style = CallButtonStyle.GLASS, size = CallButtonSize.SM)
      CallPill("Call ${m.fromName.substringBefore(' ')}", onCall, icon = "video", style = CallButtonStyle.OK, size = CallButtonSize.SM)
      val steady = if (deleteKeepsAskWidth(asked, currentLayoutClass())) Modifier.widthIn(min = deleteAskWidth()) else Modifier
      CallPill(if (confirmDelete) TAP_TO_DELETE else "Delete", onDelete, steady, icon = "trash",
          style = if (confirmDelete) CallButtonStyle.BAD else CallButtonStyle.GLASS, size = CallButtonSize.SM)
    },
)

/**
 * Whether "Delete" is as wide as its question. Once it has asked it stays so until the screen closes: shrinking when the
 * question times out would slide "Call" under a finger aiming at it. Upright there is no room to grow into, so always.
 */
internal fun deleteKeepsAskWidth(asked: Boolean, layout: LayoutClass): Boolean = asked || layout.compactPortrait

/** How wide the small [CallPill] is when it asks [TAP_TO_DELETE], at the current text size. */
@Composable
private fun deleteAskWidth(): Dp {
  val size = CallButtonSize.SM
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val style = LocalTextStyle.current.merge(TextStyle(fontSize = size.text, fontWeight = FontWeight.SemiBold))
  return remember(measurer, density, style) {
    val text = measurer.measure(TAP_TO_DELETE, style, maxLines = 1).size.width
    with(density) { text.toDp() } + size.padding * 2 + size.icon + PILL_ICON_GAP
  }
}

private const val POSITION_MS = 250L
private const val TAP_TO_DELETE = "Tap to delete"
/** Between icon and words in [CallPill]. */
private val PILL_ICON_GAP = 14.dp
