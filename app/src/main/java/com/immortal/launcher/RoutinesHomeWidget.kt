/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.Image
import androidx.compose.ui.semantics.Role
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Home's "Routines" widget (1×1): each routine's next run or today's result. Tapping opens the
 * Routines sheet with Start now; while a routine runs, tapping brings the takeover back.
 */
@Composable
internal fun RoutinesHomeWidget(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  remember(context) { RoutineEngine.init(context) }
  val revision = RoutineEngine.revision
  // The status copy only changes per minute; tick once a minute, and only while Home is in front.
  val now by produceHomeState(RoutineEngine.repo.clock.nowLocalMs()) {
    while (true) {
      value = RoutineEngine.repo.clock.nowLocalMs()
      delay(60_000 - value % 60_000)
    }
  }
  // The first frame reads synchronously so it is never blank; later reads (an edit, the minute) go to IO.
  val firstRead = remember { RoutinesHomeRead.read(RoutineEngine.repo) }
  val read by produceState(firstRead, revision, now) {
    value = withContext(Dispatchers.IO) { RoutinesHomeRead.read(RoutineEngine.repo) }
  }
  val runs = read.runs
  val use24 = rememberUse24HourClock()
  var sheet by remember { mutableStateOf(false) }
  val onOpen = { if (RoutineSchedule.active(runs) != null) RoutineEngine.reopen() else sheet = true }
  Column(modifier.padding(30.dp).clickable(role = Role.Button) { onOpen() }) {
    ApprovedHomeWidgetHeading("Routines", "tools", HomeRefinements.HeaderAction.OPEN) { onOpen() }
    Spacer(Modifier.height(22.dp))
    val list = remember(read, now) { RoutinesCardPick.pick(read.routines, runs, now) }
    val empty = RoutinesHomeRead.emptyCopy(read)
    if (empty != null) {
      Text(empty.first, color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 34.sp)
      ApprovedHomeWidgetMessage(empty.second)
    } else BoxWithConstraints(Modifier.fillMaxWidth()) {
      val rows = list.map { r -> r to RoutineSchedule.widgetStatus(r, runs, now, use24) }
      val fitted = RoutinesCardText.fit(rows.map { statusText(it.second) },
          maxWidth.value - RoutinesCardText.PICTURE_DP - RoutinesCardText.GAP_DP, LocalDensity.current.fontScale)
      Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        rows.forEachIndexed { i, (r, status) -> WidgetRow(r, status.tone, fitted.lines[i], fitted.sp) }
      }
    }
  }
  if (sheet) RoutinesSheet(read.doc ?: RoutineDoc(0, emptyList(), emptyList()), runs, now, use24, unreadable = read.doc == null) {
    sheet = false
  }
}

private fun statusText(status: RoutineSchedule.Status) =
    (if (status.tone == RoutineSchedule.Tone.DONE) "✓ " else "") + status.text

@Composable
private fun WidgetRow(r: Routine, tone: RoutineSchedule.Tone, status: String, statusSp: Int) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(RoutinesCardText.GAP_DP.dp)) {
    Image(painterResource(RoutinePictureRes.pic(r.cards.firstOrNull()?.pic ?: "shirt")), null, Modifier.size(RoutinesCardText.PICTURE_DP.dp))
    Column(Modifier.weight(1f)) {
      Text(r.name, color = ApprovedHomePalette.Text, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(status, fontSize = statusSp.sp, maxLines = 2,
          overflow = TextOverflow.Ellipsis, color = when (tone) {
            RoutineSchedule.Tone.LIVE, RoutineSchedule.Tone.DONE -> RoutineColors.Green
            RoutineSchedule.Tone.NORMAL -> ApprovedHomePalette.Secondary
          })
    }
  }
}

/** The Routines sheet: every routine with its status and Start now (edits live in Toolkit). */
@Composable
internal fun RoutinesSheet(doc: RoutineDoc, runs: Map<String, RoutineRun>, now: Long, use24: Boolean,
    unreadable: Boolean = false, onClose: () -> Unit) {
  val busy = RoutineSchedule.active(runs) != null
  Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) { ProvideHearthpaneTouchTargets {
    BoxWithConstraints(Modifier.widthIn(max = 1400.dp).fillMaxWidth(0.8f).clip(RoundedCornerShape(40.dp))
        .background(RoutineColors.Sheet).border(1.dp, RoutineColors.Border, RoundedCornerShape(40.dp)).padding(48.dp)) {
      val layout = RoutinesListLayout.of(maxWidth.value - 2 * RoutinesListLayout.ROW_PADDING_DP, LocalDensity.current.fontScale)
      Column(Modifier.fillMaxWidth()) {
        SheetHeading(layout.stacked, onClose)
        Spacer(Modifier.height(28.dp))
        if (unreadable) {
          Text("Couldn't read the routines on this Portal", color = RoutineColors.Text, fontSize = 34.sp)
          Text("Nothing was deleted.", color = RoutineColors.Muted, fontSize = 22.sp)
        } else if (doc.routines.isEmpty()) {
          Text("No routines on this Portal", color = RoutineColors.Text, fontSize = 34.sp)
          Text("Open Portal Toolkit on your phone, then Home › Routines › New routine.", color = RoutineColors.Muted, fontSize = 22.sp)
        }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
          // By start time, unlike the card: these rows have buttons and must not move under a finger.
          doc.routines.sortedBy { it.start }.forEach { r ->
            SheetRow(r, RoutineSchedule.statusLine(r, runs, now, use24), use24, layout, canStart = !busy && r.enabled) {
              onClose()
              RoutineEngine.startNow(r.id)
            }
          }
        }
      }
    }
  }}
}

/** Title, hint and Close; [stacked] gives the hint its own line under them. */
@Composable
private fun SheetHeading(stacked: Boolean, onClose: () -> Unit) {
  val hint: @Composable (Modifier) -> Unit = {
    Text("Edit them in Portal Toolkit on your phone", color = RoutineColors.Muted, fontSize = 24.sp, modifier = it)
  }
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text("Routines", color = RoutineColors.Text, fontSize = 48.sp, fontWeight = FontWeight.Bold,
        modifier = if (stacked) Modifier.weight(1f) else Modifier)
    Spacer(Modifier.width(20.dp))
    if (!stacked) hint(Modifier.weight(1f))
    SheetButton("Close", solid = false, enabled = true, onClose)
  }
  if (stacked) hint(Modifier.padding(top = 8.dp))
}

/**
 * One routine: pictures, name and times, Start now. Stacked, the pictures go under the rest and the name may wrap;
 * with large text Start now goes last, so the name has the whole width.
 */
@Composable
private fun SheetRow(r: Routine, status: String, use24: Boolean, layout: RoutinesListLayout, canStart: Boolean,
    onStart: () -> Unit) {
  Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(RoutineColors.Card)
      .padding(RoutinesListLayout.ROW_PADDING_DP.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RoutinesListLayout.ROW_GAP_DP.dp)) {
      if (!layout.stacked) SheetPictures(r, layout.pictures)
      Column(Modifier.weight(1f)) {
        Text(r.name, color = RoutineColors.Text, fontSize = 34.sp, maxLines = if (layout.stacked) 3 else 1,
            overflow = TextOverflow.Ellipsis)
        Text("${RoutineSchedule.daysText(r.days)}, ${RoutineDates.clock(r.start, use24)} to " +
            "${RoutineDates.clock(r.end, use24)}. $status", color = RoutineColors.Muted, fontSize = 22.sp)
      }
      if (!layout.buttonBelow) SheetButton("Start now", solid = true, enabled = canStart, onClick = onStart)
    }
    if (layout.stacked) SheetPictures(r, layout.pictures)
    if (layout.buttonBelow) Box(Modifier.align(Alignment.End)) {
      SheetButton("Start now", solid = true, enabled = canStart, onClick = onStart)
    }
  }
}

@Composable
private fun SheetPictures(r: Routine, count: Int) {
  Row(horizontalArrangement = Arrangement.spacedBy(RoutinesListLayout.PICTURE_GAP_DP.dp)) {
    r.cards.take(count).forEach {
      Image(painterResource(RoutinePictureRes.pic(it.pic)), null, Modifier.size(RoutinesListLayout.PICTURE_DP.dp))
    }
  }
}

@Composable
private fun SheetButton(label: String, solid: Boolean, enabled: Boolean, onClick: () -> Unit) {
  Box(Modifier.heightIn(min = 72.dp).clip(RoundedCornerShape(36.dp))
      .background(if (solid) RoutineColors.Text.copy(alpha = if (enabled) 1f else 0.3f) else RoutineColors.Raised)
      .clickable(role = Role.Button, enabled = enabled, onClick = onClick).padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
    Text(label, color = if (solid) RoutineColors.Bg else RoutineColors.Text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
  }
}

/**
 * The toast Home shows after a routine ("School morning done at 7:41 AM", "closed for today" + Undo,
 * "closed at 8:25 AM. 2 of 5 done."). Place it bottom-centre over Home; it hides itself.
 */
@Composable
internal fun RoutineHomeToast(modifier: Modifier = Modifier) {
  val t = RoutineEngine.toast ?: return
  if (RoutineEngine.screen != null || RoutineEngine.cheer != null) return
  Row(modifier.padding(start = LauncherEdge, end = LauncherEdge, bottom = 140.dp).clip(RoundedCornerShape(40.dp)).background(RoutineColors.Sheet)
      .border(1.dp, RoutineColors.Border, RoundedCornerShape(40.dp)).padding(horizontal = 34.dp, vertical = 20.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
    Text("✓", color = RoutineColors.Green, fontSize = 30.sp)
    // A long routine name wraps (two lines at most) instead of pushing Undo off the toast.
    Text(buildAnnotatedString {
      withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(t.name) }
      append(t.rest)
    }, color = RoutineColors.Text, fontSize = 28.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f, fill = false))
    t.undoRid?.let { rid ->
      Text("Undo", color = RoutineColors.Green, fontSize = 28.sp, fontWeight = FontWeight.SemiBold,
          modifier = Modifier.clickable(role = Role.Button) { RoutineEngine.undoClose(rid) }.padding(8.dp))
    }
  }
}
