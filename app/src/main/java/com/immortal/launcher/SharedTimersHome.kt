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
private const val MINUTE_MS = 60_000L
private val ChipMinHeight = 64.dp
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
  var showCustom by remember { mutableStateOf(false) }
  var showAll by remember { mutableStateOf(false) }
  val first = view.timers.firstOrNull()
  val often by rememberPreferenceSnapshot(TimerFavouritesConfig.PREFS) { TimerFavouritesConfig.chips(it) }
  ImmortalWidgetShell(title = "Timers", openPage = "timers", modifier = modifier, onOpen = { showAll = true },
      scrollContent = false) {
    TimerCardBody { room ->
      if (first == null) {
        TimerCardStarts(often, room, onStart = { name, ms -> scope.launch { sharedTimerStart(context, name, ms) } },
            onOften = { scope.launch { startOften(context, it) } }, onRemove = { scope.launch { removeOften(context, it) } },
            onCustom = { showCustom = true })
      } else {
        TimerCardRunning(first, view.timers.drop(1), view.clock, room) { action ->
          scope.launch { sharedTimerAct(context, action, first.id) }
        }
      }
    }
  }
  if (showCustom) CustomTimerDialog(onStart = { name, ms ->
    showCustom = false
    if (ms > 0L) scope.launch { if (sharedTimerStart(context, name, ms) != null) countStart(context, name, ms) }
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
    often: List<TimerFavourite>, room: Int, onStart: (String, Long) -> Unit, onOften: (TimerFavourite) -> Unit,
    onRemove: (TimerFavourite) -> Unit, onCustom: () -> Unit,
) {
  Layout(content = {
    Text("Ready", color = ApprovedHomePalette.Text, fontSize = 48.sp, lineHeight = 60.sp)
    Text("Set a timer for every room", color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        modifier = Modifier.padding(top = 8.dp))
    often.forEach { key(it.key) { OftenTimerChip(it, onRemove = { onRemove(it) }) { onOften(it) } } }
    WidgetPresetMinutes.forEach { m -> SharedTimerChip("${m}m") { onStart("$m min", m * MINUTE_MS) } }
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
    val lines = subcompose(RunningPart.OTHERS) { others.forEach { key(it.id) { OtherTimerLine(it, clock) } } }.map { it.measure(width) }
    val topHeight = top.sumOf { it.height }
    // One line of text is never taller than its line height.
    val moreHeight = MoreTimersGap.roundToPx() + ceil(MoreTimersLine.toPx()).toInt()
    val shown = TimerCardFit.others(lines.map { it.height }, moreHeight, room - topHeight)
    val more = if (shown == lines.size) emptyList()
        else subcompose(RunningPart.MORE) { MoreTimers(lines.size - shown) }.map { it.measure(width) }
    val parts = top + lines.take(shown) + more
    layout(constraints.maxWidth, parts.sumOf { it.height }) {
      var y = 0
      parts.forEach { part ->
        part.placeRelative(0, y)
        y += part.height
      }
    }
  }
}

/** "Pasta · Kitchen   04:12" */
@Composable
private fun OtherTimerLine(timer: SharedTimer, clock: State<Long>) {
  Row(Modifier.fillMaxWidth().padding(top = 12.dp).semantics(mergeDescendants = true) { },
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("${timer.name} · ${timer.room}", color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    // Outside the shortened text: a clock that stands still must say why.
    if (timer.paused) Text("Paused", color = ApprovedHomePalette.Secondary, fontSize = 20.sp, lineHeight = 28.sp, maxLines = 1)
    SharedTimerClockText(timer, clock, 26)
  }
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
  var showCustom by remember { mutableStateOf(false) }
  if (showCustom) {
    CustomTimerDialog(onStart = { name, ms ->
      showCustom = false
      if (ms > 0L) scope.launch { if (sharedTimerStart(context, name, ms) != null) countStart(context, name, ms) }
    }, onDismiss = { showCustom = false })
    return
  }
  val saved by rememberPreferenceSnapshot(TimerFavouritesConfig.PREFS) { TimerFavouritesConfig.chips(it) }
  // The page stays open after a start, so its buttons must not trade places under the finger.
  val places = remember { OftenPlaces() }
  val often = places.of(saved)
  ApprovedHomeDialog("Timers", onDismiss) {
    Text("Timers show in every room and on your phone.", color = ApprovedHomePalette.Secondary,
        fontSize = 22.sp, lineHeight = 30.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      often.forEach { favourite ->
        key(favourite.key) {
          OftenTimerChip(favourite, onRemove = { scope.launch { removeOften(context, favourite) } }) {
            scope.launch { startOften(context, favourite) }
          }
        }
      }
      DialogPresetMinutes.forEach { m ->
        SharedTimerChip("$m min") { scope.launch { sharedTimerStart(context, "$m min", m * MINUTE_MS) } }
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

/** "Pasta 10 min": a long name is shortened, the length never. Holding it removes it. */
@Composable
private fun OftenTimerChip(favourite: TimerFavourite, onRemove: () -> Unit, onStart: () -> Unit) {
  val shape = RoundedCornerShape(16.dp)
  Surface(color = ApprovedHomePalette.Chrome, shape = shape, modifier = Modifier.heightIn(min = ChipMinHeight)
      .tvFocusable(shape, onLongClick = onRemove, onLongClickLabel = "Remove this button") { onStart() }) {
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

private suspend fun startOften(context: Context, favourite: TimerFavourite) {
  if (sharedTimerStart(context, favourite.name, favourite.durationMs) != null) {
    countStart(context, favourite.name, favourite.durationMs)
  }
}

/** Only starts by hand on Home are counted; voice and the phone go to [SharedTimers] directly. */
private suspend fun countStart(context: Context, name: String, durationMs: Long) =
    withContext(Dispatchers.IO) { TimerFavouritesConfig.started(context.applicationContext, name, durationMs) }

private suspend fun removeOften(context: Context, favourite: TimerFavourite) =
    withContext(Dispatchers.IO) { TimerFavouritesConfig.remove(context.applicationContext, favourite) }
