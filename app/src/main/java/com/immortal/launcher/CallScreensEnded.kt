/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Ended and every "couldn't" outcome: honest title, what happened, one obvious next step. */
@Composable
internal fun CallEndedScreen(ended: EndedCall, motion: Boolean, onCallBack: (CallKind) -> Unit, onDone: () -> Unit) {
  val context = LocalContext.current
  val use24 = remember { runCatching { ImmortalSettings.use24HourClock(context) }.getOrDefault(false) }
  val time = remember(ended.endedMs, use24) { HouseholdClock.time(ended.endedMs, use24) }
  val copy = CallingCopy.ended(ended, time, ended.quietEndMin?.let { HouseholdClock.minuteOfDay(it, use24) })
  val normal = ended.reason in AUTO_CLOSE
  // Above the two layouts, so turning the Portal does not start it again. An error closes too, but without a countdown.
  val closing = rememberClosing(ended.id, if (normal) CallTimings.ENDED_AUTO_CLOSE_MS else CallTimings.ENDED_ERROR_CLOSE_MS,
      onClosed = onDone)
  val layout = currentLayoutClass()
  Box(Modifier.fillMaxSize()) {
    CallRingBackground(ended.peer.name, motion = false)
    if (layout.compact) { EndedCompact(ended, copy, closing.takeIf { normal }, layout, onCallBack, onDone); return@Box }
    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(30.dp)) {
      Box(Modifier.size(150.dp).background(if (copy.warn) CallColors.WarnTint else CallColors.Glass, CircleShape),
          contentAlignment = Alignment.Center) { CallIcon(copy.icon, if (copy.warn) CallColors.WarnIcon else Color.White, 70.dp) }
      CallHeadline(copy.title, copy.body, titleSize = 60.sp)
      Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        when {
          ended.reason == CallEndReason.DROP_INS_OFF -> CallPill("Ring ${ended.peer.name}", { onCallBack(CallKind.CALL) },
              icon = "phone", style = CallButtonStyle.OK, size = CallButtonSize.LG)
          copy.retry -> CallPill(if (ended.connectedMs != null || ended.direction == CallDirection.INCOMING) "Call back" else "Try again",
              { onCallBack(CallKind.CALL) }, icon = "phone", style = CallButtonStyle.OK, size = CallButtonSize.LG)
        }
        if (ended.reason == CallEndReason.NO_PERMISSION) CallPill(ALLOW_LABEL, { openAppPermissions(context) },
            icon = "lock", style = CallButtonStyle.OK, size = CallButtonSize.LG)
        if (canLeaveMessage(ended)) CallPill(CallMessageCopy.LEAVE, { leaveMessage(context, ended, onDone) }, icon = "msg",
            style = CallButtonStyle.GLASS, size = CallButtonSize.LG)
        CallPill(if (copy.retry || ended.reason == CallEndReason.DROP_INS_OFF) "Close" else "Done", onDone,
            style = CallButtonStyle.GLASS, size = CallButtonSize.LG)
      }
      if (normal) ClosingLine(closing)
    }
  }
}

/** Compact ended: the same content, smaller icon and title, medium buttons that wrap when they do not fit, kept off the edges. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun androidx.compose.foundation.layout.BoxScope.EndedCompact(ended: EndedCall, copy: CallingCopy.Ended, closing: State<Int>?,
    layout: LayoutClass, onCallBack: (CallKind) -> Unit, onDone: () -> Unit) {
  val r = CallsCompactLayout.ring(layout)
  Column(Modifier.align(Alignment.Center).padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(r.gap.dp)) {
    Box(Modifier.size(ENDED_ICON_COMPACT).background(if (copy.warn) CallColors.WarnTint else CallColors.Glass, CircleShape),
        contentAlignment = Alignment.Center) { CallIcon(copy.icon, if (copy.warn) CallColors.WarnIcon else Color.White, 56.dp) }
    CallHeadline(copy.title, copy.body, titleSize = r.endedTitle.sp, subSize = r.sub.sp)
    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
      when {
        ended.reason == CallEndReason.DROP_INS_OFF -> CallPill("Ring ${ended.peer.name}", { onCallBack(CallKind.CALL) },
            icon = "phone", style = CallButtonStyle.OK)
        copy.retry -> CallPill(if (ended.connectedMs != null || ended.direction == CallDirection.INCOMING) "Call back" else "Try again",
            { onCallBack(CallKind.CALL) }, icon = "phone", style = CallButtonStyle.OK)
      }
      val context = LocalContext.current
      if (ended.reason == CallEndReason.NO_PERMISSION) CallPill(ALLOW_LABEL, { openAppPermissions(context) }, icon = "lock",
          style = CallButtonStyle.OK)
      if (canLeaveMessage(ended)) {
        CallPill(if (layout.compactPortrait) "Message" else CallMessageCopy.LEAVE, { leaveMessage(context, ended, onDone) }, icon = "msg",
            style = CallButtonStyle.GLASS)
      }
      CallPill(if (copy.retry || ended.reason == CallEndReason.DROP_INS_OFF) "Close" else "Done", onDone, style = CallButtonStyle.GLASS)
    }
    closing?.let { ClosingLine(it) }
  }
}

/** The count for the eye; a screen reader gets one sentence that stays the same, or it would read every second. */
@Composable
private fun ClosingLine(seconds: State<Int>) {
  Text("Closing in ${seconds.value} s", color = Color.White.copy(alpha = 0.5f), fontSize = 22.sp,
      modifier = Modifier.clearAndSetSemantics { contentDescription = "Closes by itself after a few seconds" })
}

/**
 * Whole seconds until [onClosed] is called, [afterMs] after call [id] was first shown. The count and the closing share one
 * end time on the clock since boot, so it never closes at "1", and a page made anew goes on where it was. [wait] is for tests.
 */
@Composable
internal fun rememberClosing(id: String, afterMs: Long, wait: suspend (Long) -> Unit = { delay(it) }, onClosed: () -> Unit): State<Int> =
    key(id) {
      val endAt = rememberSaveable { SystemClock.elapsedRealtime() + afterMs }
      val seconds = remember { mutableIntStateOf(secondsLeft(endAt - SystemClock.elapsedRealtime())) }
      val closed by rememberUpdatedState(onClosed)
      LaunchedEffect(Unit) {
        while (true) {
          val left = endAt - SystemClock.elapsedRealtime()
          if (left <= 0) break
          val shown = secondsLeft(left)
          seconds.intValue = shown
          // To the next whole second, so a late wake-up is made good.
          wait(left - (shown - 1) * SECOND_MS)
        }
        closed()
      }
      seconds
    }

/** Rounded up: "1" stands until the very end. */
private fun secondsLeft(ms: Long): Int = ((ms.coerceAtLeast(0) + SECOND_MS - 1) / SECOND_MS).toInt()

/**
 * Mock `noanswerScr` / `callQuietScr`: an outgoing call that nobody took can leave a video message.
 * Phase 2b: phones too, including one whose Portal Toolkit was closed (it collects the message later).
 */
internal fun canLeaveMessage(ended: EndedCall): Boolean =
    ended.direction == CallDirection.OUTGOING && ended.kind == CallKind.CALL &&
        (ended.reason in MESSAGE_REASONS || (ended.peer.phone && ended.reason == CallEndReason.OFFLINE)) &&
        CallMessages.canSend(ended.peer)

private fun leaveMessage(context: android.content.Context, ended: EndedCall, onDone: () -> Unit) {
  onDone()
  CallMessages.compose(context, ended.peer, callId = ended.id)
}

private val MESSAGE_REASONS = setOf(CallEndReason.NO_ANSWER, CallEndReason.DECLINED, CallEndReason.QUIET, CallEndReason.BUSY,
    CallEndReason.MISSED)

/** Volume popover above the controls: slider, Quieter / Louder (±10 %), the echo note. */
@Composable
internal fun CallVolumePopover(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val volume = remember { CallVolume(context) }
  var level by remember { mutableIntStateOf(volume.level()) }
  fun step(delta: Int) { level = volume.step(level, delta) }
  val pct = CallVolumeMath.percent(level, volume.max)
  // Compact: never wider than the window (the caller insets it); the designed 620 when it fits.
  val width = if (currentLayoutClass().compact) Modifier.widthIn(max = 620.dp).fillMaxWidth() else Modifier.width(620.dp)
  Column(modifier.then(width).callPanel(CallColors.Popover, RoundedCornerShape(36.dp)).padding(32.dp),
      verticalArrangement = Arrangement.spacedBy(22.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
      CallIcon("volLow", Color.White, 32.dp)
      Box(Modifier.weight(1f).height(20.dp).background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(10.dp))) {
        Box(Modifier.fillMaxWidth(pct / PERCENT.toFloat()).height(20.dp).background(Color.White, RoundedCornerShape(10.dp)))
      }
      CallIcon("vol", Color.White, 32.dp)
      Text("$pct%", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      VolumeStep("Quieter", Modifier.weight(1f)) { step(-1) }
      VolumeStep("Louder", Modifier.weight(1f)) { step(1) }
    }
    Text(CallingCopy.VOLUME_NOTE, color = Color.White.copy(alpha = 0.6f), fontSize = 21.sp, textAlign = TextAlign.Start)
  }
}

@Composable
private fun VolumeStep(label: String, modifier: Modifier, onClick: () -> Unit) {
  Box(modifier.height(76.dp).background(CallColors.Glass, RoundedCornerShape(24.dp)).callClick(label, true, onClick),
      contentAlignment = Alignment.Center) { Text(label, color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.SemiBold) }
}

/** "Allow" on Camera or microphone not allowed: a denied-for-good permission can't be asked for again in-app. */
private const val ALLOW_LABEL = "Open permissions"

private fun openAppPermissions(context: android.content.Context) {
  val intent = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
      android.net.Uri.fromParts("package", context.packageName, null)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
  runCatching { context.startActivity(intent) }.onFailure {
    android.widget.Toast.makeText(context, "Allow the camera and microphone for Hearthpane in Android Settings",
        android.widget.Toast.LENGTH_LONG).show()
  }
}

private val AUTO_CLOSE = setOf(CallEndReason.HUNG_UP, CallEndReason.LEFT, CallEndReason.CANCELLED, CallEndReason.DECLINED,
    CallEndReason.CAP_REACHED, CallEndReason.MISSED)
private val ENDED_ICON_COMPACT = 120.dp
private const val PERCENT = 100
private const val SECOND_MS = 1_000L
