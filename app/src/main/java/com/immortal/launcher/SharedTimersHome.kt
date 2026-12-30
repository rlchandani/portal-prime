/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val WidgetPresetMinutes = listOf(1, 5, 10)
private val DialogPresetMinutes = listOf(1, 5, 10, 15, 30)
private val ChipMinHeight = 64.dp
/** The tallest text on an other timer's line is its 26 sp clock. */
private val OtherTimerLineHeight = 33.sp
private val OtherTimerGap = 12.dp
private val MoreTimersLine = 28.sp
private val MoreTimersGap = 12.dp

/**
 * Home "Timers" widget: the household timers (started here, in another room or on the phone).
 * Shows the next one to end with Pause/Resume and +1 min (Stop while it rings), as many of the others
 * as fit whole and how many are left. When none runs: quick 1/5/10 minute starts, behind the timers used
 * often here if that is switched on ([TimerFavouritesConfig]). The header opens [ApprovedHomeTimerEditor].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SharedTimersWidget(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val view = rememberSharedTimers(context)
  val scope = rememberCoroutineScope()
  val starts = rememberHomeTimerStarts(context)
  var showCustom by remember { mutableStateOf(false) }
  var showAll by remember { mutableStateOf(false) }
  val first = view.timers.firstOrNull()
  val often by rememberPreferenceSnapshot(TimerFavouritesConfig.PREFS) { TimerFavouritesConfig.chips(it) }
  ImmortalWidgetShell(title = "Timers", openPage = "timers", modifier = modifier, onOpen = { showAll = true },
      scrollContent = false) {
    TimerCardBody { room ->
      TimerCardPlace(first, often, starts, onAct = { action, id -> scope.launch { sharedTimerAct(context, action, id) } },
          remove = { scope.launch { removeOften(context, it) } }, ask = { it, yes, no -> RemoveOftenDialog(it, yes, no) },
          ready = { hold -> TimerCardStarts(often, room, starts, onHold = hold, onCustom = { showCustom = true }) },
          running = { timer, onAct -> TimerCardRunning(timer, view.timers.drop(1), view.clock, room, onAct) })
    }
  }
  if (showCustom) CustomTimerDialog(onStart = { name, ms ->
    showCustom = false
    starts.named(name, ms)
  }, onDismiss = { showCustom = false })
  if (showAll) ApprovedHomeTimersPage { showAll = false }
}

/** The card below its heading. It still scrolls when even the least doesn't fit; [content] gets the visible height in pixels. */
@Composable
private fun TimerCardBody(content: @Composable ColumnScope.(room: Int) -> Unit) {
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val room = constraints.maxHeight
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { content(room) }
  }
}

/**
 * "Ready" and the starts: the timers used [often], the fixed minutes, then Custom. Only as many of [often] are
 * drawn as leave the minutes and Custom in sight; the line below "Ready" goes only when that makes room for one more.
 */
@Composable
private fun TimerCardStarts(
    often: List<TimerFavourite>, room: Int, starts: TimerStarts, onHold: (TimerFavourite) -> Unit, onCustom: () -> Unit,
) {
  Layout(content = {
    Text("Ready", color = ApprovedHomePalette.Text, fontSize = 48.sp, lineHeight = 60.sp)
    Text("Set a timer for every room", color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        modifier = Modifier.padding(top = 8.dp))
    often.forEach { key(it.key) { OftenTimerChip(it, starts, onHold) } }
    WidgetPresetMinutes.forEach { m -> SharedTimerChip("${m}m") { starts.preset(m) } }
    SharedTimerChip("Custom", onCustom)
  }, modifier = Modifier.fillMaxWidth()) { measurables, constraints ->
    val width = constraints.maxWidth
    val parts = measurables.map { it.measure(Constraints(maxWidth = width)) }
    val ready = parts[0]
    val hint = parts[1]
    val fixed = parts.takeLast(WidgetPresetMinutes.size + 1)
    val favourites = parts.subList(2, parts.size - fixed.size)
    val gap = 8.dp.roundToPx()
    val above = 16.dp.roundToPx()
    val lineHeight = (favourites + fixed).maxOf { it.height }
    fun fitting(height: Int) = TimerCardFit.favourites(favourites.map { it.width }, fixed.map { it.width }, gap, width,
        lineHeight, height)
    val roomBelowReady = room - ready.height - above
    val count = fitting(roomBelowReady)
    val showHint = fitting(roomBelowReady - hint.height) == count
    val chips = favourites.take(count) + fixed
    val lines = TimerCardFit.lines(chips.map { it.width }, gap, width)
    val top = ready.height + (if (showHint) hint.height else 0) + above
    layout(width, top + TimerCardFit.linesHeight(lines.size, lineHeight, gap)) {
      ready.placeRelative(0, 0)
      if (showHint) hint.placeRelative(0, ready.height)
      lines.forEachIndexed { row, line ->
        var x = 0
        line.forEach { index ->
          chips[index].placeRelative(x, top + row * (lineHeight + gap))
          x += chips[index].width + gap
        }
      }
    }
  }
}

private enum class RunningPart { FIRST, OTHERS, MORE }

/** The next timer to end with its controls, then a line for each of the [others] that fits whole, then how many are left. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimerCardRunning(
    first: SharedTimer, others: List<SharedTimer>, clock: State<Long>, room: Int, onAct: (SharedTimerAction) -> Unit,
) {
  SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
    val width = Constraints(maxWidth = constraints.maxWidth)
    val top = subcompose(RunningPart.FIRST) {
      Column(Modifier.fillMaxWidth()) {
        SharedTimerClockText(first, clock, 48)
        Text("${first.name} · ${sharedTimerSubtitle(first)}", color = ApprovedHomePalette.Secondary, fontSize = 22.sp,
            lineHeight = 30.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          SharedTimerControls(first, onAct = onAct)
        }
      }
    }.map { it.measure(width) }
    // Known before composing: a line that isn't drawn isn't composed either, so it doesn't tick.
    val lineHeight = OtherTimerGap.roundToPx() + ceil(OtherTimerLineHeight.toPx()).toInt()
    val moreHeight = MoreTimersGap.roundToPx() + ceil(MoreTimersLine.toPx()).toInt()
    val shown = TimerCardFit.others(others.size, lineHeight, moreHeight, room - top.sumOf { it.height })
    val pausedTime = TimerCardFit.showsPausedTime(constraints.maxWidth.toDp().value, fontScale)
    val lines = subcompose(RunningPart.OTHERS) {
      others.take(shown).forEach { key(it.id) { OtherTimerLine(it, clock, pausedTime) } }
    }.map { it.measure(width) }
    val more = if (shown == others.size) emptyList()
        else subcompose(RunningPart.MORE) { MoreTimers(others.size - shown) }.map { it.measure(width) }
    val parts = top + lines + more
    layout(constraints.maxWidth, parts.sumOf { it.height }) {
      var y = 0
      parts.forEach { part ->
        part.placeRelative(0, y)
        y += part.height
      }
    }
  }
}

/** "Pasta · Kitchen   04:12", or "Pasta · Kitchen   Paused · 04:12" (without the time in a narrow card: the name needs the room). */
@Composable
private fun OtherTimerLine(timer: SharedTimer, clock: State<Long>, pausedTime: Boolean) {
  val height = with(LocalDensity.current) { OtherTimerLineHeight.toDp() }
  Row(Modifier.fillMaxWidth().padding(top = OtherTimerGap).height(height).semantics(mergeDescendants = true) { },
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("${timer.name} · ${timer.room}", color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    OtherTimerEnd(timer, pausedTime) { clock.value }
  }
}

@Composable
private fun OtherTimerEnd(timer: SharedTimer, pausedTime: Boolean, now: () -> Long) {
  Text(otherTimerEnd(timer, pausedTime, now), color = if (timer.paused) ApprovedHomePalette.Secondary else ApprovedHomePalette.Text,
      fontSize = if (timer.paused) 20.sp else 26.sp, lineHeight = if (timer.paused) 28.sp else 32.5.sp, maxLines = 1)
}

/** The end of an other timer's line. Only a running one reads the clock ([now]), so only that one ticks. */
internal fun otherTimerEnd(timer: SharedTimer, pausedTime: Boolean, now: () -> Long): String = when (timer.state) {
  SharedTimerState.RINGING -> "Time’s up"
  SharedTimerState.PAUSED ->
    if (pausedTime) "Paused · ${ApprovedToolsEverydayValidation.timerClock(timer.remainingMs)}" else "Paused"
  else -> ApprovedToolsEverydayValidation.timerClock(timer.remaining(now()))
}

@Composable
private fun MoreTimers(count: Int) {
  Text(if (count == 1) "1 more timer" else "$count more timers", color = ApprovedHomePalette.Secondary, fontSize = 20.sp,
      lineHeight = MoreTimersLine, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = MoreTimersGap))
}

/** Every household timer with its controls, plus starts (Home widget header, widget Settings). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ApprovedHomeTimerEditor(onDismiss: () -> Unit) {
  val context = LocalContext.current
  val view = rememberSharedTimers(context)
  val scope = rememberCoroutineScope()
  val starts = rememberHomeTimerStarts(context)
  var showCustom by remember { mutableStateOf(false) }
  if (showCustom) {
    CustomTimerDialog(onStart = { name, ms ->
      showCustom = false
      starts.named(name, ms)
    }, onDismiss = { showCustom = false })
    return
  }
  val saved by rememberPreferenceSnapshot(TimerFavouritesConfig.PREFS) { TimerFavouritesConfig.chips(it) }
  // The page stays open after a start, so its buttons must not trade places under the finger.
  val places = remember { OftenPlaces() }
  val often = places.of(saved)
  OftenTimersPlace(often, remove = { scope.launch { removeOften(context, it) } },
      ask = { it, yes, no -> RemoveOftenDialog(it, yes, no) }) { hold ->
    ApprovedHomeDialog("Timers", onDismiss) {
      Text("Timers show in every room and on your phone.", color = ApprovedHomePalette.Secondary,
          fontSize = 22.sp, lineHeight = 30.sp)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        often.forEach { favourite ->
          key(favourite.key) { OftenTimerChip(favourite, starts, hold) }
        }
        DialogPresetMinutes.forEach { m ->
          SharedTimerChip("$m min") { starts.preset(m) }
        }
        SharedTimerChip("Custom") { showCustom = true }
      }
      if (often.isNotEmpty()) Text("Touch and hold a timer you named to remove its button.", color = ApprovedHomePalette.Secondary,
          fontSize = 20.sp, lineHeight = 28.sp)
      if (view.timers.isEmpty()) {
        Text("No timers running.", color = ApprovedHomePalette.Secondary, fontSize = 24.sp, lineHeight = 32.sp)
      }
      view.timers.forEach { timer ->
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
              Text(timer.name, color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium,
                  maxLines = 1, overflow = TextOverflow.Ellipsis)
              Text(sharedTimerSubtitle(timer), color = ApprovedHomePalette.Secondary, fontSize = 20.sp, lineHeight = 28.sp)
            }
            SharedTimerClockText(timer, view.clock, 40)
          }
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SharedTimerControls(timer, withCancel = true) { action -> scope.launch { sharedTimerAct(context, action, timer.id) } }
          }
        }
      }
    }
  }
}

@Composable
private fun SharedTimerControls(timer: SharedTimer, withCancel: Boolean = false, onAct: (SharedTimerAction) -> Unit) {
  when (timer.state) {
    SharedTimerState.RINGING -> SharedTimerChip("Stop") { onAct(SharedTimerAction.STOP) }
    SharedTimerState.PAUSED -> SharedTimerChip("Resume") { onAct(SharedTimerAction.RESUME) }
    else -> SharedTimerChip("Pause") { onAct(SharedTimerAction.PAUSE) }
  }
  SharedTimerChip("+1 min") { onAct(SharedTimerAction.ADD) }
  if (withCancel && timer.state != SharedTimerState.RINGING) SharedTimerChip("Cancel") { onAct(SharedTimerAction.CANCEL) }
}

/** Only this text reads the ticking clock. */
@Composable
private fun SharedTimerClockText(timer: SharedTimer, clock: State<Long>, sizeSp: Int) {
  val now by clock
  val text = if (timer.state == SharedTimerState.RINGING) "Time’s up"
      else ApprovedToolsEverydayValidation.timerClock(timer.remaining(now))
  Text(text, color = ApprovedHomePalette.Text, fontSize = sizeSp.sp, lineHeight = (sizeSp * 1.25f).sp)
}

@Composable
private fun SharedTimerChip(label: String, onClick: () -> Unit) {
  val shape = RoundedCornerShape(16.dp)
  Surface(color = ApprovedHomePalette.Chrome, shape = shape,
      modifier = Modifier.heightIn(min = ChipMinHeight).tvFocusable(shape) { onClick() }) {
    Text(label, color = ApprovedHomePalette.Accent, fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 17.dp))
  }
}

/** "Pasta 10 min": a long name is shortened, the length never. Holding it asks to remove it. */
@Composable
private fun OftenTimerChip(favourite: TimerFavourite, starts: TimerStarts, onHold: (TimerFavourite) -> Unit) {
  val shape = RoundedCornerShape(16.dp)
  Surface(color = ApprovedHomePalette.Chrome, shape = shape, modifier = Modifier.heightIn(min = ChipMinHeight)
      .tvFocusable(shape, onLongClick = { onHold(favourite) }, onLongClickLabel = "Remove this button") {
        starts.named(favourite.name, favourite.durationMs)
      }) {
    Row(Modifier.padding(horizontal = 18.dp, vertical = 17.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(favourite.name, color = ApprovedHomePalette.Accent, fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium,
          maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
      Text(TimerFavourites.length(favourite.durationMs), color = ApprovedHomePalette.Accent, fontSize = 22.sp, lineHeight = 30.sp,
          fontWeight = FontWeight.Medium, maxLines = 1)
    }
  }
}

/** Keeps the page's buttons where they were first shown ([TimerFavourites.inPlace]). */
private class OftenPlaces {
  private var shown = emptyList<TimerFavourite>()

  fun of(now: List<TimerFavourite>): List<TimerFavourite> = TimerFavourites.inPlace(shown, now).also { shown = it }
}

@Composable
private fun RemoveOftenDialog(favourite: TimerFavourite, onRemove: () -> Unit, onCancel: () -> Unit) {
  ApprovedHomeDialog("Remove ${favourite.name} ${TimerFavourites.length(favourite.durationMs)}?", onCancel) {
    Text("Start it by name twice and the button is back. A running timer keeps running.",
        color = ApprovedHomePalette.Secondary, fontSize = 23.sp, lineHeight = 31.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
      ApprovedHomeTextButton("Cancel", onClick = onCancel)
      ApprovedHomeTextButton("Remove", onClick = onRemove)
    }
  }
}

@Composable
private fun rememberHomeTimerStarts(context: Context): TimerStarts = rememberTimerStarts(
    start = { name, ms -> sharedTimerStart(context, name, ms) != null }, count = { name, ms -> countStart(context, name, ms) })

/** Only starts by hand on Home are counted; voice and the phone go to [SharedTimers] directly. */
private suspend fun countStart(context: Context, name: String, durationMs: Long) =
    withContext(Dispatchers.IO) { TimerFavouritesConfig.started(context.applicationContext, name, durationMs) }

private suspend fun removeOften(context: Context, favourite: TimerFavourite) =
    withContext(Dispatchers.IO) { TimerFavouritesConfig.remove(context.applicationContext, favourite) }
