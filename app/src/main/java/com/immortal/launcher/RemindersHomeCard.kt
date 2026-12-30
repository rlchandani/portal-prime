/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TICK_SETTLE_MS = 420L
internal const val PROBLEM_SHOWN_MS = 10_000L

/**
 * The personal Home's Reminders card (the mock's "Reminders · 🔒 Just you"): the person's own
 * reminders, then the household's. Private rows become soft bars while someone else is near, with
 * the "N private — someone's here · Show" pill. Tap the box to tick one off; tap the text to edit. What doesn't fit is
 * counted in a last line ([RemindersCardLayout]), which opens the whole list.
 */
@Composable
internal fun PersonalRemindersCard(ui: WhosThereUi, p: WhosTherePerson, modifier: Modifier) {
  val context = LocalContext.current
  LaunchedEffect(Unit) { withContext(Dispatchers.IO) { ReminderStore.ensureLoaded(context) } }
  val state by ReminderStore.state.collectAsState()
  val card = remember(state, p, ui.people, ui.hidePrivate) { ReminderVisibility.homeCard(state, p, ui.people, ui.hidePrivate) }
  // An open sheet belongs to its person: the card stays in place when the next person's Home comes up.
  var sheet by remember(p.id) { mutableStateOf<ReminderVisibility.OpenSheet?>(null) }
  var list by remember(p.id) { mutableStateOf(false) }
  // The card's own: a tick in the list is still carried out when the list closes at once.
  val scope = rememberCoroutineScope()
  val ticks = remember { ReminderTicks() }
  SideEffect { ticks.keepOpen(state) }
  val clock = rememberReminderScreenClock(state)
  val row: @Composable (ReminderVisibility.Row) -> Unit = { r ->
    androidx.compose.runtime.key(r.reminder.id) {
      ReminderRow(r, ReminderDue.homeTag(r, clock.nowMs, clock.zone, clock.use24), ticks, scope, onEdit = {
        sheet = ReminderVisibility.OpenSheet.over(r.reminder, ui)
      })
    }
  }
  PersonalCardFrame(modifier, "Reminders", {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      AddChip { sheet = ReminderVisibility.OpenSheet.over(null, ui) }
      if (card.hasPrivate) OwnerChip(null, "Just you", lock = true) else OwnerChip(p)
    }
  }) {
    if (card.rows.isEmpty()) {
      ApprovedHomeWidgetMessage("Nothing to remember. Tap + or say “Hey Jarvis, remind me to…”")
      return@PersonalCardFrame
    }
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
      val layout = RemindersCardLayout.of(card, maxHeight.value, LocalDensity.current.fontScale, ui.canReveal)
      Column(Modifier.fillMaxSize()) {
        Column(verticalArrangement = Arrangement.spacedBy(RemindersCardLayout.ROW_GAP_DP.dp)) {
          card.rows.take(layout.rows).forEach { row(it) }
          layout.line?.let { MoreLine(it, unseenTickProblem(ticks, card.unseen(layout.rows))) { list = true } }
        }
        if (card.privateHidden > 0) {
          Spacer(Modifier.weight(1f))
          PrivatePill(card.privateHidden, privatePillReason(ui), ui.canReveal)
        }
      }
    }
  }
  // Decided while drawing, so a private sheet is covered in the same picture as its row.
  val shown = sheet?.under(ui, state, p)
  SideEffect { if (sheet != shown) sheet = shown }
  if (shown != null) {
    val cover = ReminderSheetCover(whosThereLabel(ui), ui.canReveal) { shown.covered(ui, state, p, it) }
    ReminderEditSheet(shown.reminder, p, ui.people, cover) { sheet = null }
  } else if (list) {
    // Back here after an edit. Private ones leave it in the same picture as they are covered on the card.
    ToolsSheet("Reminders", { list = false }, actions = { ToolsButton("Close") { list = false } }) {
      if (card.all.isEmpty()) ToolsText("Nothing to remember.", secondary = true)
      Column(verticalArrangement = Arrangement.spacedBy(RemindersCardLayout.ROW_GAP_DP.dp)) { card.listed.forEach { row(it) } }
      if (card.privateHidden > 0) PrivatePill(card.privateHidden, privatePillReason(ui), ui.canReveal)
    }
  }
}

/** "and 3 more", under the titles and as high as a row; [problem] takes its place while there is one. */
@Composable
private fun MoreLine(text: String, problem: String?, onOpen: () -> Unit) {
  Box(Modifier.fillMaxWidth().heightIn(min = RemindersCardLayout.ROW_DP.dp)
      .tvFocusable(RoundedCornerShape(14.dp), focusScale = 1f, ringColor = ApprovedHomePalette.Accent,
          onClickLabel = "Show all reminders", onClick = onOpen), contentAlignment = Alignment.CenterStart) {
    // The rows' own letters and two lines: it must fit the narrow column with large type.
    if (problem != null) Text(problem, color = ApprovedHomePalette.Text, fontSize = 17.sp, lineHeight = 20.sp, maxLines = 2,
        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 58.dp).semantics { liveRegion = LiveRegionMode.Polite })
    else Text(text, color = ApprovedHomePalette.Secondary, fontSize = 21.sp, fontWeight = FontWeight.Medium, maxLines = 1,
        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 58.dp))
  }
}

/** The tick of one row, new for each [key]. What went wrong is said for [PROBLEM_SHOWN_MS], counted anew for every try. */
@Composable
internal fun rememberReminderTick(key: Any? = null, wait: suspend (Long) -> Unit = { delay(it) }): MutableState<ReminderTick> {
  val state = remember(key) { mutableStateOf(ReminderTick()) }
  ReminderProblemTimer(state, wait)
  return state
}

/**
 * The ticks of the card, by reminder. The card and its open list draw the same reminder in two rows, and the list
 * can close before the answer is there: what went wrong is then still said by the row on the card.
 */
internal class ReminderTicks {
  private val byId = mutableMapOf<String, MutableState<ReminderTick>>()

  fun of(id: String): MutableState<ReminderTick> = byId.getOrPut(id) { mutableStateOf(ReminderTick()) }

  /** Forgets those that are done or gone, so one that is opened again comes back with an empty box. */
  fun keepOpen(s: ReminderState) { byId.keys.retainAll { s.reminders[it]?.open == true } }
}

/** The same for a row whose tick is kept in [ticks], where it outlives the row. */
@Composable
internal fun rememberReminderTick(ticks: ReminderTicks, id: String, wait: suspend (Long) -> Unit = { delay(it) }): MutableState<ReminderTick> {
  val state = ticks.of(id)
  ReminderProblemTimer(state, wait)
  return state
}

/** What went wrong with one of [ids], which have no row on the card; said for as long as a row would say it. */
@Composable
internal fun unseenTickProblem(ticks: ReminderTicks, ids: List<String>, wait: suspend (Long) -> Unit = { delay(it) }): String? {
  var problem: String? = null
  ids.forEach { id ->
    androidx.compose.runtime.key(id) {
      val said = rememberReminderTick(ticks, id, wait).value.problem(short = true)
      if (problem == null) problem = said
    }
  }
  return problem
}

@Composable
private fun ReminderProblemTimer(state: MutableState<ReminderTick>, wait: suspend (Long) -> Unit) {
  val now = state.value
  LaunchedEffect(state, now) {
    if (now.failed) {
      wait(PROBLEM_SHOWN_MS)
      // A tap in this very moment has already replaced it.
      if (state.value == now) state.value = now.shown()
    }
  }
}

@Composable
private fun ReminderRow(row: ReminderVisibility.Row, tag: String?, ticks: ReminderTicks, scope: CoroutineScope, onEdit: () -> Unit) {
  val context = LocalContext.current
  var tick by rememberReminderTick(ticks, row.reminder.id)
  val ticked = tick.ticked
  // The box that is empty again says "try again"; the longer text is cut in a narrow column with large type.
  val problem = tick.problem(short = true)
  val fade by animateFloatAsState(if (ticked) 0.45f else 1f, tween(TICK_SETTLE_MS.toInt()), label = "tick")
  val r = row.reminder
  val bar = ApprovedHomePalette.Chrome
  // The bars only cover what is drawn: a screen reader must not get the title or the time either.
  val covered = if (row.redacted) Modifier.clearAndSetSemantics {
    contentDescription = listOfNotNull("Private reminder", problem).joinToString(". ")
  } else Modifier
  Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).graphicsLayer { alpha = fade }.then(covered), verticalAlignment = Alignment.CenterVertically) {
    val box = RoundedCornerShape(8.dp)
    Box(Modifier.size(52.dp).tvFocusable(RoundedCornerShape(14.dp), focusScale = 1f, ringColor = ApprovedHomePalette.Accent,
        enabled = !row.redacted && !ticked) {
      tick = tick.tapped()
      scope.launch {
        delay(TICK_SETTLE_MS)
        val result = withContext(Dispatchers.IO) {
          ReminderSheetForm.attempt("done") { RemindersFeature.setDone(context, r.id, true) }
        }
        tick = tick.answered(result)
      }
    }.semantics { contentDescription = "Mark ${r.title} done" },
        contentAlignment = Alignment.Center) {
      Box(Modifier.size(26.dp).clip(box).background(if (ticked) ApprovedHomePalette.Accent else androidx.compose.ui.graphics.Color.Transparent)
          .approvedOutline(box), contentAlignment = Alignment.Center) {
        if (ticked) WhosThereGlyph(WtGlyph.CHECK, ApprovedHomePalette.Card, 20.dp)
      }
    }
    Text(r.title, color = ApprovedHomePalette.Text, fontSize = 23.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 6.dp).weight(1f).redacted(row.redacted, bar)
            .tvFocusable(RoundedCornerShape(10.dp), focusScale = 1f, ringColor = ApprovedHomePalette.Accent,
                enabled = !row.redacted, onClick = onEdit))
    // Two lines beside the title are no higher than the row: no other row is pushed out.
    if (problem != null) Text(problem, color = ApprovedHomePalette.Text, fontSize = 17.sp, lineHeight = 20.sp, maxLines = 2,
        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp).weight(1.5f, fill = false)
            .semantics { liveRegion = LiveRegionMode.Polite })
    else if (tag != null) Tag(tag, home = !row.mine, hidden = row.redacted)
  }
}

@Composable
private fun Tag(text: String, home: Boolean, hidden: Boolean) {
  Row(Modifier.padding(start = 10.dp).height(30.dp).clip(RoundedCornerShape(9.dp)).background(ApprovedHomePalette.Chrome)
      .padding(horizontal = 10.dp).redacted(hidden, ApprovedHomePalette.Chrome),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    if (home) ApprovedHomeIcon("home", Modifier.size(18.dp))
    Text(text, color = ApprovedHomePalette.Secondary, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
  }
}

@Composable
private fun AddChip(onClick: () -> Unit) {
  val shape = RoundedCornerShape(18.dp)
  Box(Modifier.size(36.dp).clip(shape).background(ApprovedHomePalette.Chrome)
      .tvFocusable(shape, focusScale = 1f, ringColor = ApprovedHomePalette.Accent, onClick = onClick)
      .semantics { contentDescription = "Add a reminder" }, contentAlignment = Alignment.Center) {
    Text("+", color = ApprovedHomePalette.Secondary, fontSize = 26.sp, fontWeight = FontWeight.Medium)
  }
}

/** Why the lock pill hides them, in its few words. */
internal fun privatePillReason(ui: WhosThereUi): String = when (ReminderVisibility.whyHidden(ui)) {
  ReminderVisibility.HideReason.KIDS_MODE -> "Kids mode"
  ReminderVisibility.HideReason.IN_DOUBT -> "not sure it’s you"
  ReminderVisibility.HideReason.CALL -> "you’re in a call"
  ReminderVisibility.HideReason.OTHERS_NEAR, null -> "someone’s here"
}

/** The mock's lock pill: "3 private — someone’s here · Show" (Show only for the owner). */
@Composable
private fun PrivatePill(count: Int, why: String, canReveal: Boolean) {
  Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(ApprovedHomePalette.Chrome)
      .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    WhosThereGlyph(WtGlyph.LOCK, ApprovedHomePalette.Secondary, 24.dp)
    Text("$count private — $why", color = ApprovedHomePalette.Secondary, fontSize = 19.sp,
        modifier = Modifier.padding(start = 10.dp).weight(1f), maxLines = 1)
    if (canReveal) ApprovedHomeTextButton("Show") { WhosThere.reveal() }
  }
}
