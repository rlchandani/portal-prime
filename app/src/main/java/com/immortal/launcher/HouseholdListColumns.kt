/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import kotlin.math.roundToInt

private val ROW = 100.dp
/** Where row [index] of a single column begins. */
internal fun householdRowTop(index: Int): Dp = ROW * index
private val COL_GAP = 40.dp

/** Right pane: open items in two columns (long-press a name to drag), then the Done section. */
@Composable
internal fun HouseholdListColumns(view: HouseholdListView, toast: HouseholdListToast, singleColumn: Boolean,
                                  onOpenItem: (String) -> Unit, onClearDone: () -> Unit, modifier: Modifier = Modifier,
                                  footer: (@Composable () -> Unit)? = null, scroll: ScrollState = rememberScrollState()) {
  Column(modifier.verticalScroll(scroll)) {
    ListSections(view, toast, singleColumn, onOpenItem, onClearDone, scroll)
    footer?.invoke() // compact portrait: in the same scroll
  }
}

/** Open items, then Done, straight into the scrolling column [scroll] belongs to. */
@Composable
private fun ListSections(view: HouseholdListView, toast: HouseholdListToast, singleColumn: Boolean,
                         onOpenItem: (String) -> Unit, onClearDone: () -> Unit, scroll: ScrollState) {
  val palette = LocalApprovedPalette.current
  val open = remember(view.list) { view.list.open() }
  val done = remember(view.list) { view.list.done() }
  val showWho = rememberShowWho()
  var doneOpen by remember { mutableStateOf(true) }
  var doneOpenings by remember { mutableIntStateOf(0) }
  val cols = if (singleColumn) 1 else 2
  val openRows = HouseholdListWindow.rowCount(open.size, cols)
  val rowsInAll = openRows + if (doneOpen) HouseholdListWindow.rowCount(done.size, cols) else 0
  if (open.isEmpty() && done.isEmpty()) {
    Text("The list is empty", color = palette.text, fontSize = 34.sp, lineHeight = 42.sp)
    Spacer(Modifier.height(10.dp))
    Text("Anything you add shows up on every Portal and in Portal Toolkit on everyone’s phone.", color = palette.secondary,
        fontSize = 22.sp, lineHeight = 30.sp)
    return
  }
  if (open.isEmpty()) Text("Everything’s ticked off", color = palette.text, fontSize = 34.sp, lineHeight = 42.sp,
      modifier = Modifier.padding(vertical = 24.dp))
  else ItemGrid(open, cols, view, showWho, toast, onOpenItem, draggable = true, scroll, rowsAbove = 0, rowsInAll)
  if (done.isEmpty()) return
  val firstDone = ROW * minOf(HouseholdListWindow.rowCount(done.size, cols), 2)
  Row(Modifier.startShownWhenOpened(doneOpenings, firstDone).fillMaxWidth().padding(top = 24.dp, bottom = 12.dp),
      verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.heightIn(min = 64.dp).tvFocusableRow {
      if (!doneOpen) doneOpenings++
      doneOpen = !doneOpen
    }.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Text(if (doneOpen) "⌄" else "›", color = palette.secondary, fontSize = 26.sp)
      Text("Done (${done.size})", color = palette.secondary, fontSize = 24.sp, lineHeight = 30.sp, maxLines = 1)
    }
    Spacer(Modifier.weight(1f))
    ApprovedHomePillButton("Clear done", onClick = onClearDone)
  }
  if (doneOpen) ItemGrid(done, cols, view, showWho, toast, onOpenItem, draggable = false, scroll,
      rowsAbove = openRows, rowsInAll)
}

/** "Who and when under each item", read once for the whole list and followed while it is open. */
@Composable
private fun rememberShowWho(): Boolean {
  val context = LocalContext.current
  var showWho by remember { mutableStateOf(HouseholdListConfig.load(context).showWho) }
  DisposableEffect(context) {
    val stop = HouseholdListConfig.observe(context) { showWho = HouseholdListConfig.load(context).showWho }
    onDispose { stop() }
  }
  return showWho
}

/** The row being dragged in one grid. Rows keep this one object, so a list change doesn't touch the others. */
@Stable
private class RowDrag {
  var id by mutableStateOf<String?>(null)
    private set
  /** Read only where the row is placed, so a moving finger recomposes nothing. */
  var offset by mutableStateOf(Offset.Zero)
    private set
  /** Set by the grid on each pass: moves an item by an offset, in the list as it is then. */
  var onDrop: (String, Offset) -> Unit = { _, _ -> }

  fun start(item: String) { id = item; offset = Offset.Zero }
  fun move(item: String, by: Offset) { if (id == item) offset += by }
  /** [item] null: whatever is dragged. A row also cancels when it leaves the screen, which must not end another's drag. */
  fun cancel(item: String? = null) { if (item == null || id == item) id = null }
  fun end(item: String) {
    if (id != item) return
    id = null
    onDrop(item, offset)
  }
}

/**
 * [items] at fixed places in a box of their full height, so scrolling, dragging and keys work as if every row were
 * there; only rows near the visible part are built ([HouseholdListWindow]). [rowsAbove]: rows of the grid before this
 * one; with what else is above it, measured when placed, they say where it starts. [rowsInAll]: both grids' rows.
 */
@Composable
private fun ItemGrid(items: List<HouseholdItem>, cols: Int, view: HouseholdListView, showWho: Boolean, toast: HouseholdListToast,
                     onOpenItem: (String) -> Unit, draggable: Boolean, scroll: ScrollState, rowsAbove: Int,
                     rowsInAll: Int) {
  val context = LocalContext.current
  val density = LocalDensity.current
  val rows = HouseholdListWindow.rowCount(items.size, cols)
  val rowPx = with(density) { ROW.toPx() }
  val screenPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.roundToPx() }
  val rowsAbovePx = (rowsAbove * rowPx).roundToInt()
  var extraAbove by remember { mutableIntStateOf(0) }
  var focused by remember { mutableStateOf<String?>(null) }
  val drag = remember { RowDrag() }
  val lines = remember { HouseholdRowLines() }
  // The list changed under the finger: the row goes back, as its place may be another now.
  LaunchedEffect(items) { drag.cancel() }
  val near by remember(scroll, screenPx, rowPx, rows, rowsAbovePx, rowsInAll) {
    derivedStateOf {
      HouseholdListWindow.near(HouseholdListWindow.within(scroll.value, rowsInAll, rowPx), rowsAbovePx + extraAbove, screenPx, rowPx, rows)
    }
  }
  BoxWithConstraints(Modifier.onPlaced { extraAbove = it.positionInParent().y.roundToInt() - rowsAbovePx }.fillMaxWidth().height(ROW * rows)) {
    val cellW = (maxWidth - COL_GAP * (cols - 1)) / cols
    val pitchX = with(density) { (cellW + COL_GAP).toPx() }
    SideEffect {
      drag.onDrop = { id, by ->
        val index = items.indexOfFirst { it.id == id }
        val target = if (index < 0) index else HouseholdListWindow.dropIndex(index, by.x, by.y, pitchX, rowPx, items.size, cols)
        if (target != index) {
          val rest = items.filter { it.id != id }
          context.runListCommand(toast) { c, s, now -> c.moveBefore(s, id, rest.getOrNull(target)?.id, now) }
        }
      }
    }
    val dragId = drag.id
    val focusRows = HouseholdListWindow.around(focused?.let { id -> items.indexOfFirst { it.id == id } } ?: -1, rows)
    val dragIndex = dragId?.let { id -> items.indexOfFirst { it.id == id } } ?: -1
    HouseholdListWindow.build(items.size, cols, near, focusRows, dragIndex).forEach { index ->
      val item = items[index]
      key(item.id) {
        val isDragged = dragId == item.id
        val base = IntOffset(((index / rows) * pitchX).roundToInt(), ((index % rows) * rowPx).roundToInt())
        Box(Modifier.offset { if (isDragged) base + IntOffset(drag.offset.x.roundToInt(), drag.offset.y.roundToInt()) else base }
            .width(cellW).height(ROW).zIndex(if (isDragged) 1f else 0f)
            .then(if (isDragged) Modifier.shadow(12.dp, RoundedCornerShape(18.dp)) else Modifier)
            .onFocusChanged { if (it.hasFocus) { focused = item.id } else if (focused == item.id) { focused = null } }) {
          BigRow(item, lines.line(item, view.sync, view.now, view.use24, showWho), toast, onOpenItem,
              drag.takeIf { draggable })
        }
      }
    }
  }
}

/** One item. It gets its line ready-made, not the clock, so a passing second or another row's tick leaves it alone. */
@Composable
private fun BigRow(item: HouseholdItem, line: HouseholdRowLine, toast: HouseholdListToast, onOpenItem: (String) -> Unit,
                   drag: RowDrag?) {
  val context = LocalContext.current
  val palette = LocalApprovedPalette.current
  val fresh = line.tone == HouseholdRowLine.Tone.FRESH
  val done = item.done.value
  val dragModifier = if (drag == null) Modifier else Modifier.pointerInput(item.id, drag) {
    detectDragGesturesAfterLongPress(
        onDragStart = { drag.start(item.id) },
        onDrag = { change, amount -> change.consume(); drag.move(item.id, amount) },
        onDragCancel = { drag.cancel(item.id) },
        onDragEnd = { drag.end(item.id) })
  }
  Row(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp))
      .background(if (fresh) HouseholdListColors.Green.copy(alpha = .12f) else palette.background)
      .padding(start = if (fresh) 14.dp else 0.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    Box(Modifier.size(68.dp).clip(RoundedCornerShape(16.dp))
        .tvFocusableRow { context.runListCommand(toast) { c, s, now -> c.toggle(s, item.id, now) } }
        .semantics { contentDescription = "${if (done) "Untick" else "Tick"} ${item.text.value}" },
        contentAlignment = Alignment.Center) { HouseholdCheckbox(done, fresh, size = 48.dp) }
    Column(Modifier.weight(1f).fillMaxHeight().then(dragModifier).tvFocusableRow { onOpenItem(item.id) },
        verticalArrangement = Arrangement.Center) {
      Text(item.text.value, color = if (done) palette.secondary else palette.text, fontSize = 30.sp, lineHeight = 38.sp,
          maxLines = 1, overflow = TextOverflow.Ellipsis, textDecoration = if (done) TextDecoration.LineThrough else null)
      val color = when (line.tone) {
        HouseholdRowLine.Tone.FRESH -> HouseholdListColors.Green
        HouseholdRowLine.Tone.NOTE -> HouseholdListColors.Amber
        HouseholdRowLine.Tone.PLAIN -> palette.secondary
      }
      line.text?.let { Text(it, color = color, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    Box(Modifier.size(68.dp).clip(RoundedCornerShape(16.dp))
        .tvFocusableRow { context.runListCommand(toast) { c, s, now -> c.remove(s, item.id, now) } }
        .semantics { contentDescription = "Remove ${item.text.value}" }, contentAlignment = Alignment.Center) {
      ApprovedHomeIcon("x", Modifier.size(28.dp), tint = palette.secondary)
    }
  }
}
