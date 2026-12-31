/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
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
private val ChipGap = 8.dp
private val NameGap = 8.dp
private val ButtonsGap = 16.dp
private val NameLine = 30.sp
private const val TIME_SP = 48
private const val CLOCK_LINE = 1.25f
/** Where the card is too low for its usual time and name, or the time too wide. */
private const val TIGHT_TIME_SP = 36
private val TightNameLine = 27.sp

/**
 * Home "Timers" widget: the household timers (started here, in another room or on the phone).
 * Shows the next one to end with Pause/Resume and +1 min (Stop while it rings), as many of the others
 * as fit whole and how many are left. When none runs: quick 1/5/10 minute starts, behind the timers used
 * often here if that is switched on ([TimerFavouritesConfig]). The header opens [ApprovedHomeTimerEditor].
 */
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
 * "Ready" and the starts: the timers used [often], the fixed minutes, then Custom. Only whole rows are drawn, and only
 * as many of [often] as leave the minutes and Custom in sight ([TimerCardFit.starts]).
 */
@Composable
private fun TimerCardStarts(
    often: List<TimerFavourite>, room: Int, starts: TimerStarts, onHold: (TimerFavourite) -> Unit, onCustom: () -> Unit,
) {
  Layout(content = {
    Text("Ready", color = ApprovedHomePalette.Text, fontSize = 48.sp, lineHeight = 60.sp)
    Text("Set a timer for every room", color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp)
    often.forEach { key(it.key) { OftenTimerChip(it, starts, onHold) } }
    WidgetPresetMinutes.forEach { m -> SharedTimerChip("${m}m") { starts.preset(m) } }
    SharedTimerChip("Custom", onCustom)
  }, modifier = Modifier.fillMaxWidth()) { measurables, constraints ->
    val width = constraints.maxWidth
    val parts = measurables.map { it.measure(Constraints(maxWidth = width)) }
    val ready = parts[0]
    val hint = parts[1]
    val custom = parts.last()
    val minutes = parts.dropLast(1).takeLast(WidgetPresetMinutes.size)
    val favourites = parts.subList(2, parts.size - minutes.size - 1)
    val gap = ChipGap.roundToPx()
    val sizes = TimerCardFit.StartsSizes(ready = ready.height, hint = hint.height, hintGap = NameGap.roundToPx(),
        above = ButtonsGap.roundToPx(), chip = parts.drop(2).maxOf { it.height }, gap = gap)
    val plan = TimerCardFit.starts(favourites.map { it.width }, minutes.map { it.width }, custom.width, sizes, width, room)
    val chips = favourites.take(plan.favourites) + minutes.take(plan.minutes) + custom
    val lines = TimerCardFit.lines(chips.map { it.width }, gap, width)
    val top = sizes.top(plan.head)
    layout(width, top + TimerCardFit.linesHeight(lines.size, sizes.chip, gap)) {
      if (plan.head.ready) ready.placeRelative(0, 0)
      if (plan.head.hint) hint.placeRelative(0, if (plan.head.ready) ready.height + sizes.hintGap else 0)
      placeChips(chips, lines, top, sizes.chip, gap)
    }
  }
}

/** [lines] of [chips] (their indices) from [top] down. */
private fun Placeable.PlacementScope.placeChips(chips: List<Placeable>, lines: List<List<Int>>, top: Int, lineHeight: Int, gap: Int) {
  lines.forEachIndexed { row, line ->
    var x = 0
    line.forEach { index ->
      chips[index].placeRelative(x, top + row * (lineHeight + gap))
      x += chips[index].width + gap
    }
  }
}

private enum class RunningPart { BUTTONS, TIME, NAME, OTHERS, MORE }

/**
 * The next timer to end with its controls, then a line for each of the [others] that fits whole, then how many are left.
 * What doesn't fit whole in [room] isn't drawn ([TimerCardFit.running]).
 */
@Composable
private fun TimerCardRunning(
    first: SharedTimer, others: List<SharedTimer>, clock: State<Long>, room: Int, onAct: (SharedTimerAction) -> Unit,
) {
  SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
    val cardWidth = constraints.maxWidth
    val width = Constraints(maxWidth = cardWidth)
    val buttons = subcompose(RunningPart.BUTTONS) { SharedTimerControls(first, onAct = onAct) }.map { it.measure(width) }
    val sizes = runningSizes(chip = buttons.maxOf { it.height })
    val rows = TimerCardFit.lines(buttons.map { it.width }, sizes.gap, cardWidth)
    // Known before composing: a line that isn't drawn isn't composed either, so it doesn't tick.
    val plan = TimerCardFit.running(sizes, rows.size, first.state == SharedTimerState.RINGING, others.size, room)
    val hidden = others.size - plan.others
    val beside = buttons.first().takeIf { plan.buttonBeside }
    val timeWidth = if (beside == null) cardWidth else (cardWidth - beside.width - sizes.gap).coerceAtLeast(0)
    val time = subcompose(RunningPart.TIME) {
      FirstTimerTime(first, clock, plan.tight, timeWidth)
    }.map { it.measure(Constraints(maxWidth = timeWidth)) }
    val name = if (!plan.name) emptyList() else subcompose(RunningPart.NAME) {
      FirstTimerName(first, plan.tight, behind = if (plan.countWithName) hidden else 0)
    }.map { it.measure(width) }
    val pausedTime = TimerCardFit.showsPausedTime(cardWidth.toDp().value, fontScale)
    val lines = subcompose(RunningPart.OTHERS) {
      others.take(plan.others).forEach { key(it.id) { OtherTimerLine(it, clock, pausedTime) } }
    }.map { it.measure(width) }
    val more = if (hidden == 0 || plan.countWithName) emptyList()
        else subcompose(RunningPart.MORE) { MoreTimers(hidden) }.map { it.measure(width) }

    val headHeight = maxOf(if (plan.tight) sizes.tightTime else sizes.time, beside?.height ?: 0)
    val nameTop = headHeight + if (plan.tight) 0 else sizes.nameGap
    val nameEnd = if (plan.name) nameTop + (if (plan.tight) sizes.tightName else sizes.name) else headHeight
    val buttonsTop = nameEnd + sizes.above
    val buttonsEnd = if (plan.buttonRows == 0) nameEnd
        else buttonsTop + TimerCardFit.linesHeight(plan.buttonRows, sizes.chip, sizes.gap)
    val below = lines + more
    layout(cardWidth, buttonsEnd + below.sumOf { it.height }) {
      time.forEach { it.placeRelative(0, (headHeight - it.height) / 2) }
      beside?.placeRelative(cardWidth - beside.width, (headHeight - beside.height) / 2)
      name.forEach { it.placeRelative(0, nameTop) }
      placeChips(buttons, rows.take(plan.buttonRows), buttonsTop, sizes.chip, sizes.gap)
      var y = buttonsEnd
      below.forEach { part ->
        part.placeRelative(0, y)
        y += part.height
      }
    }
  }
}

private fun Density.runningSizes(chip: Int): TimerCardFit.RunningSizes {
  fun line(height: TextUnit) = ceil(height.toPx()).toInt()
  return TimerCardFit.RunningSizes(
      time = line((TIME_SP * CLOCK_LINE).sp), tightTime = line((TIGHT_TIME_SP * CLOCK_LINE).sp),
      nameGap = NameGap.roundToPx(), name = line(NameLine), tightName = line(TightNameLine),
      above = ButtonsGap.roundToPx(), chip = chip, gap = ChipGap.roundToPx(),
      other = OtherTimerGap.roundToPx() + line(OtherTimerLineHeight), more = MoreTimersGap.roundToPx() + line(MoreTimersLine))
}

/**
 * The time in [width] pixels, smaller where "1:23:45" would be cut. The box keeps its width, so a tick measures the text
 * and not the whole card.
 */
@Composable
private fun FirstTimerTime(timer: SharedTimer, clock: State<Long>, tight: Boolean, width: Int) {
  val measurer = rememberTextMeasurer()
  val usual = LocalTextStyle.current.merge(TextStyle(fontSize = TIME_SP.sp, lineHeight = (TIME_SP * CLOCK_LINE).sp))
  // Changes with the number of digits only, not with every tick.
  val digits by remember(timer, clock) { derivedStateOf { sharedTimerClock(timer, clock.value).replace(AnyDigit, "0") } }
  val fits = remember(measurer, usual, digits, width) {
    measurer.measure(digits, usual, softWrap = false, maxLines = 1).size.width <= width
  }
  Box(Modifier.fillMaxWidth()) {
    SharedTimerClockText(timer, clock, if (tight || !fits) TIGHT_TIME_SP else TIME_SP, maxLines = 1)
  }
}

/** "Kettle · Kitchen", and "+4 more" after it when the others have no line of their own ([behind] of them). */
@Composable
private fun FirstTimerName(timer: SharedTimer, tight: Boolean, behind: Int) {
  val line = if (tight) TightNameLine else NameLine
  val size = if (tight) 20.sp else 22.sp
  Row(Modifier.fillMaxWidth().height(with(LocalDensity.current) { line.toDp() }),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("${timer.name} · ${sharedTimerSubtitle(timer)}", color = ApprovedHomePalette.Secondary, fontSize = size,
        lineHeight = line, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    if (behind > 0) Text("+$behind more", color = ApprovedHomePalette.Text, fontSize = size, lineHeight = line, maxLines = 1,
        modifier = Modifier.semantics { contentDescription = moreTimers(behind) })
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

private fun moreTimers(count: Int) = if (count == 1) "1 more timer" else "$count more timers"

@Composable
private fun MoreTimers(count: Int) {
  Text(moreTimers(count), color = ApprovedHomePalette.Secondary, fontSize = 20.sp,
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

private val AnyDigit = Regex("[0-9]")

private fun sharedTimerClock(timer: SharedTimer, now: Long): String =
    if (timer.state == SharedTimerState.RINGING) "Time’s up" else ApprovedToolsEverydayValidation.timerClock(timer.remaining(now))

/** Only this text reads the ticking clock. */
@Composable
private fun SharedTimerClockText(timer: SharedTimer, clock: State<Long>, sizeSp: Int, maxLines: Int = Int.MAX_VALUE) {
  val now by clock
  Text(sharedTimerClock(timer, now), color = ApprovedHomePalette.Text, fontSize = sizeSp.sp, lineHeight = (sizeSp * CLOCK_LINE).sp,
      maxLines = maxLines, overflow = TextOverflow.Ellipsis)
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
