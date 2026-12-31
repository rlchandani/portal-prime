/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val KID_CARDS_TAG = "WhosThereKidCards"
private const val MINUTE_MS = 60_000L

/**
 * Kids' and teens' cards reuse the existing Chores and Routines data: recognition only picks the
 * board. A person matches a chores kid / routine kid by name (case-insensitive), so the household
 * sets those up once in Portal Toolkit as today.
 */
@Composable
internal fun WhosThereKidChoresCard(p: WhosTherePerson, modifier: Modifier) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  // Null until the chores are read; then whether some of them couldn't be.
  var lost by remember { mutableStateOf<Boolean?>(null) }
  LaunchedEffect(Unit) {
    lost = withContext(Dispatchers.IO) {
      runCatching { ChoreStore.ensureLoaded(context.applicationContext) }
      ChoreStore.lostSome(context.applicationContext)
    }
  }
  val state by ChoreStore.state.collectAsState()
  val day by produceHomeState(ChoreStore.today()) {
    while (true) { value = ChoreStore.today(); delay(MINUTE_MS - ChoreStore.clock() % MINUTE_MS) }
  }
  val mine = remember(state, day, p.name) { WhosThereKidDay.chores(state, day, p.name) }
  // Coming back to Home is a new visit: only then may the list sort itself again.
  val active = LocalApprovedLauncherPageActive.current
  var visit by remember { mutableIntStateOf(0) }
  LaunchedEffect(active) { if (active) visit++ }
  ApprovedHomeSurface(modifier) {
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        // One line whatever the number: a tenth star must not wrap the title and push the list down.
        Row(Modifier.weight(1f)) {
          Text("Chores", color = ApprovedHomePalette.Secondary, fontSize = 23.sp, fontWeight = FontWeight.Medium, maxLines = 1,
              overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
          if (mine != null) Text(" · ${mine.week.stars} ⭐", color = ApprovedHomePalette.Secondary, fontSize = 23.sp,
              fontWeight = FontWeight.Medium, maxLines = 1)
        }
        OwnerChip(p)
      }
      when {
        mine != null -> KidChoreList(mine, day, visit) { item -> scope.launch { tapChore(context, mine.kid.id, item) } }
        // Until the chores are read nobody knows whether this child has any.
        else -> lost?.let { ApprovedHomeWidgetMessage(WhosThereKidDay.noChild(p.name, it)) }
      }
    }
  }
}

/** Every chore of today in a list that scrolls, under one line that says how the day stands. */
@Composable
private fun ColumnScope.KidChoreList(mine: ChoreBoard.KidToday, day: Int, visit: Int, onTap: (ChoreBoard.Item) -> Unit) {
  val order = remember { WhosThereKidDay.VisitOrder() }
  val chores = remember(mine, day, visit) { order.arrange(mine.kid.id, day, visit, mine.items) }
  val list = rememberLazyListState()
  LaunchedEffect(mine.kid.id, day, visit) { list.scrollToItem(0) }
  if (chores.isEmpty()) {
    ApprovedHomeWidgetMessage(WhosThereKidDay.summary(chores))
    return
  }
  // Two lines of room, with or without the button: the list below never moves when either text changes.
  Row(Modifier.fillMaxWidth().height(atLeast(64.dp, 60.sp)), verticalAlignment = Alignment.CenterVertically) {
    Text(WhosThereKidDay.summary(chores), color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp,
        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    if (list.canScrollForward || list.canScrollBackward) MoreChores(list)
  }
  LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
    items(chores, key = { it.chore.id }) { item -> KidChoreRow(item) { onTap(item) } }
  }
}

/** [text] grows with the font size; [least] is the touch size. */
@Composable
private fun atLeast(least: Dp, text: TextUnit): Dp = with(LocalDensity.current) { maxOf(least, text.toDp()) }

/** "2 more" scrolls on to the chores that don't fit; at the end it leads back. As wide for both texts. */
@Composable
private fun MoreChores(list: LazyListState) {
  val scope = rememberCoroutineScope()
  val more by remember(list) {
    derivedStateOf {
      val info = list.layoutInfo
      val lastWhole = info.visibleItemsInfo.lastOrNull { it.offset + it.size <= info.viewportEndOffset }?.index
          ?: (list.firstVisibleItemIndex - 1)
      WhosThereKidDay.hiddenBelow(info.totalItemsCount, lastWhole)
    }
  }
  val shape = RoundedCornerShape(18.dp)
  Box(Modifier.width(atLeast(64.dp, 94.sp)).fillMaxHeight().clip(shape)
      .tvFocusable(shape, focusScale = 1f, ringColor = ApprovedHomePalette.Accent, onClickLabel = "scroll") {
        val next = if (more > 0) list.layoutInfo.totalItemsCount - more else 0
        scope.launch { list.animateScrollToItem(next.coerceAtLeast(0)) }
      }, contentAlignment = Alignment.Center) {
    Text(if (more > 0) "$more more" else "To top", color = ApprovedHomePalette.Accent, fontSize = 20.sp,
        fontWeight = FontWeight.Medium, maxLines = 1)
  }
}

@Composable
private fun KidChoreRow(item: ChoreBoard.Item, onTap: () -> Unit) {
  val done = item.done && !item.waiting
  val shape = RoundedCornerShape(18.dp)
  // The second line has its room from the start: a tick that waits doesn't push the rows below down.
  Row(Modifier.fillMaxWidth().height(atLeast(64.dp, 56.sp)).clip(shape)
      .semantics { contentDescription = WhosThereKidDay.spoken(item) }
      .tvFocusable(shape, focusScale = 1f, ringColor = ApprovedHomePalette.Accent, onClick = onTap)
      .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    val mark = when {
      item.waiting -> ChoreTokens.Waiting
      done -> WtGreen
      else -> ApprovedHomePalette.Chrome
    }
    Box(Modifier.size(34.dp).clip(CircleShape).background(mark), contentAlignment = Alignment.Center) {
      if (done) WhosThereGlyph(WtGlyph.CHECK, Color.White, 22.dp)
      if (item.waiting) Text("…", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
    Column(Modifier.padding(start = 14.dp).weight(1f)) {
      Text(item.chore.title, color = ApprovedHomePalette.Text, fontSize = 24.sp, lineHeight = 30.sp, maxLines = 1,
          overflow = TextOverflow.Ellipsis, textDecoration = if (done) TextDecoration.LineThrough else null)
      if (item.waiting) Text(WhosThereKidDay.WAITING, color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp,
          maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Text("+${item.chore.stars}", color = ApprovedHomePalette.Secondary, fontSize = 20.sp)
  }
}

/** Ticks (or takes back) [item] off the main thread; a tap that didn't save says so, as on the shared card. */
private suspend fun tapChore(context: Context, kid: String, item: ChoreBoard.Item) {
  val app = context.applicationContext
  val message = withContext(Dispatchers.IO) {
    WhosThereKidDay.tapMessage({ what, e -> Log.w(KID_CARDS_TAG, "chore tap $what", e) }) { ChoresFeature.toggle(app, kid, item) }
  }
  if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

@Composable
internal fun WhosThereKidRoutineCard(p: WhosTherePerson, modifier: Modifier) {
  val context = LocalContext.current
  remember(context) { RoutineEngine.init(context) }
  val revision = RoutineEngine.revision
  val now by produceHomeState(RoutineEngine.repo.clock.nowLocalMs()) {
    while (true) {
      value = RoutineEngine.repo.clock.nowLocalMs()
      delay(MINUTE_MS - value % MINUTE_MS)
    }
  }
  // Null until the first read is back: the card says nothing yet instead of "make a routine".
  val read by produceState<RoutinesHomeRead?>(null, revision, now) {
    value = withContext(Dispatchers.IO) { RoutinesHomeRead.read(RoutineEngine.repo) }
  }
  val current = read
  ApprovedHomeSurface(modifier) {
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${p.name}’s routines", color = ApprovedHomePalette.Secondary, fontSize = 23.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f))
        OwnerChip(p)
      }
      if (current != null) KidRoutines(p, current)
    }
  }
}

@Composable
private fun KidRoutines(p: WhosTherePerson, read: RoutinesHomeRead) {
  if (read.doc == null) {
    ApprovedHomeWidgetMessage("Couldn't read routines. Nothing was deleted.")
    return
  }
  val use24 = rememberUse24HourClock()
  val rows = remember(read, p.name, use24) { WhosThereKidDay.routines(read.doc, read.runs, read.now, p.name, use24) }
  if (rows.isEmpty()) {
    ApprovedHomeWidgetMessage("Make a picture routine for ${p.name} in Portal Toolkit")
    return
  }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val fontScale = LocalDensity.current.fontScale
    val room = WhosThereKidDay.statusRoomDp(rows, maxWidth.value, fontScale)
    val fitted = RoutinesCardText.fit(rows.map { it.status.text }, room, fontScale)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
      rows.forEachIndexed { i, row -> KidRoutineRow(row, fitted.lines[i], fitted.sp) }
    }
  }
}

/** Only the running routine looks like a button and is one: a tap brings its pictures back. */
@Composable
private fun KidRoutineRow(row: WhosThereKidDay.RoutineRow, status: String, statusSp: Int) {
  val shape = RoundedCornerShape(22.dp)
  val base = Modifier.fillMaxWidth().heightIn(min = 84.dp)
  val look = if (row.live) base.clip(shape).background(ApprovedHomePalette.Chrome)
      .tvFocusable(shape, focusScale = 1f, ringColor = ApprovedHomePalette.Accent, onClickLabel = "open") { RoutineEngine.reopen() }
      else base.semantics(mergeDescendants = true) {}
  Row(look.padding(horizontal = WhosThereKidDay.ROW_PADDING_DP.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(row.routine.name, color = ApprovedHomePalette.Text, fontSize = 27.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
          overflow = TextOverflow.Ellipsis)
      Text(status, color = if (row.status.tone == RoutineSchedule.Tone.LIVE) WtGreen else ApprovedHomePalette.Secondary,
          fontSize = statusSp.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Text(row.count, color = ApprovedHomePalette.Text, fontSize = WhosThereKidDay.COUNT_SP.sp, fontWeight = FontWeight.Medium)
  }
}
