/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets

/**
 * The Home "Household list" widget: how many are open, as many whole rows as the card holds
 * ([HouseholdListCardLayout]) and the sync state on the last line. Tapping a box ticks the item
 * (toast with Undo); tapping anywhere else opens the full list; the header's Settings opens the
 * list settings. Items that arrived from another device in the last minute get a green ring and
 * "Just now, Rohit’s Pixel".
 */
@Composable
internal fun HouseholdListWidget(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val view = rememberHouseholdListView()
  val toast = remember { HouseholdListToast() }
  // Followed live so "Show ticked items on the widget" applies as soon as it is switched.
  var display by remember { mutableStateOf(HouseholdListConfig.load(context)) }
  DisposableEffect(context) {
    val stop = HouseholdListConfig.observe(context) { display = HouseholdListConfig.load(context) }
    // Read after subscribing so a change between composition and this effect is not missed.
    display = HouseholdListConfig.load(context)
    onDispose { stop() }
  }
  val guard = remember { HouseholdListTapGuard() }
  val open = { if (guard.allows(SystemClock.elapsedRealtime())) HouseholdListActivity.open(context) }
  BoxWithConstraints(modifier.tvFocusableRow { open() }) {
    val density = LocalDensity.current
    // 64 dp of the real screen in this card's dp: the small Portal draws its cards denser.
    val touch = LocalViewConfiguration.current.minimumTouchTargetSize.height.value
        .coerceAtLeast(HouseholdListCardLayout.TOUCH_DP)
    val fit = remember(maxWidth, maxHeight, density.fontScale, touch) {
      HouseholdListCardLayout.fit(maxWidth.value, maxHeight.value, density.fontScale, touch)
    }
    Column(Modifier.fillMaxSize().padding(HouseholdListCardLayout.PADDING_DP.dp)
        .semantics { contentDescription = "Open the household list" }) {
      ApprovedHomeWidgetHeading(HouseholdListCardLayout.title(view.list.open().size, fit), "todo",
          spokenTitle = "Household list") { HouseholdListActivity.open(context, settings = true) }
      Spacer(Modifier.height(HouseholdListCardLayout.HEADING_GAP_DP.dp))
      val scaled = remember(density, fit.scale) { Density(density.density * fit.scale, density.fontScale) }
      CompositionLocalProvider(LocalDensity provides scaled) {
        ProvideHearthpaneTouchTargets {
          // The weight makes the last line measure first: whatever the list needs, it keeps its height.
          Column(Modifier.weight(1f).fillMaxWidth()) { WidgetBody(view, toast, guard, display.widgetShowsDone, fit, open) }
          WidgetFooter(view, toast)
        }
      }
    }
  }
}

@Composable
private fun ColumnScope.WidgetBody(view: HouseholdListView, toast: HouseholdListToast,
                                   guard: HouseholdListTapGuard, showDone: Boolean,
                                   fit: HouseholdListCardLayout.Fit, onOpen: () -> Unit) {
  val palette = LocalApprovedPalette.current
  val status = view.status
  val openItems = view.list.open()
  val doneItems = view.list.done()
  // Sizes in the fit are the card's own dp; this body is drawn in a denser scale.
  val rowHeight = (fit.rowDp / fit.scale).dp
  when {
    status.kind == HouseholdListSyncStatus.Kind.FIRST -> {
      Text(status.long, color = palette.secondary, fontSize = 22.sp, lineHeight = 30.sp)
      Spacer(Modifier.height(18.dp))
      repeat(fit.rows) { SkeletonRow(rowHeight) }
    }
    openItems.isEmpty() && !(showDone && doneItems.isNotEmpty()) -> EmptyWidgetBody(doneItems.size, onOpen)
    else -> {
      val shown = HouseholdListCardLayout.shown(openItems.size, doneItems.size, showDone, fit)
      WidgetCount(openItems.size, fit.count)
      val box = (fit.touchDp / fit.scale).dp
      openItems.take(shown.open).forEach { item -> key(item.id) { WidgetRow(item, view, toast, guard, rowHeight, box) } }
      doneItems.take(shown.done).forEach { item -> key(item.id) { WidgetRow(item, view, toast, guard, rowHeight, box) } }
      if (shown.more > 0) {
        Spacer(Modifier.height(HouseholdListCardLayout.MORE_GAP_DP.dp))
        Text("and ${shown.more} more", color = palette.secondary, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1)
      }
    }
  }
}

/** "6 to get": the number large where the card has room, else one plain line, else in the heading. */
@Composable
private fun WidgetCount(open: Int, count: HouseholdListCardLayout.Count) {
  val palette = LocalApprovedPalette.current
  when (count) {
    HouseholdListCardLayout.Count.LARGE ->
      Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("$open", color = palette.text, fontSize = 64.sp, lineHeight = count.lineSp.sp, maxLines = 1)
        Text("to get", color = palette.secondary, fontSize = 22.sp, lineHeight = 36.sp, maxLines = 1)
      }
    HouseholdListCardLayout.Count.SMALL ->
      Text("$open to get", color = palette.secondary, fontSize = 22.sp, lineHeight = count.lineSp.sp, maxLines = 1)
    HouseholdListCardLayout.Count.TITLE -> return
  }
  Spacer(Modifier.height(count.gapDp.dp))
}

@Composable
private fun WidgetRow(item: HouseholdItem, view: HouseholdListView, toast: HouseholdListToast,
                      guard: HouseholdListTapGuard, height: Dp, box: Dp) {
  val context = LocalContext.current
  val palette = LocalApprovedPalette.current
  val fresh = view.sync.arrivalLine(item, view.now, view.use24)
  val kept = HouseholdListNotes.note(item) != null
  val shape = RoundedCornerShape(16.dp)
  Row(Modifier.fillMaxWidth().height(height)
      .then(if (fresh != null) Modifier.border(3.dp, HouseholdListColors.Green, shape).padding(horizontal = 12.dp) else Modifier),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Box(Modifier.size(box).clip(shape)
        .tvFocusableRow {
          if (guard.tick(SystemClock.elapsedRealtime())) context.runListCommand(toast) { c, s, now -> c.toggle(s, item.id, now) }
        }
        .semantics { contentDescription = "${if (item.done.value) "Untick" else "Tick"} ${item.text.value}" },
        contentAlignment = Alignment.Center) { HouseholdCheckbox(item.done.value, fresh != null) }
    Column(Modifier.weight(1f)) {
      Text(item.text.value, color = if (item.done.value) palette.secondary else palette.text, fontSize = 28.sp,
          lineHeight = 36.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
          textDecoration = if (item.done.value) TextDecoration.LineThrough else null)
      when {
        fresh != null -> Text(fresh, color = HouseholdListColors.Green, fontSize = 18.sp, lineHeight = 24.sp, maxLines = 1)
        kept -> Text("Kept after a conflict", color = HouseholdListColors.Amber, fontSize = 18.sp, lineHeight = 24.sp,
            maxLines = 1)
      }
    }
  }
}

@Composable
private fun ColumnScope.EmptyWidgetBody(doneCount: Int, onAdd: () -> Unit) {
  val palette = LocalApprovedPalette.current
  Text(if (doneCount > 0) "All done" else "Nothing on the list", color = palette.text, fontSize = 34.sp, lineHeight = 42.sp)
  Spacer(Modifier.height(8.dp))
  Text(if (doneCount > 0) "$doneCount ticked off. Add the next thing here, on another Portal or in Portal Toolkit."
       else "Add something here, on another Portal or in Portal Toolkit on your phone.",
      color = palette.secondary, fontSize = 22.sp, lineHeight = 30.sp, overflow = TextOverflow.Ellipsis,
      // The button is measured first, so a short card shortens this text and not the button.
      modifier = Modifier.weight(1f, fill = false))
  Spacer(Modifier.height(18.dp))
  ApprovedHomePillButton("+  Add an item", onClick = onAdd)
}

/** Undo toast for a tick made on the widget, a sync notice, or the sync line. */
@Composable
private fun WidgetFooter(view: HouseholdListView, toast: HouseholdListToast) {
  val context = LocalContext.current
  val palette = LocalApprovedPalette.current
  val current = toast.current?.takeIf { view.now - it.second < HouseholdListSyncState.NOTICE_MS }
  val notice = view.notice
  LaunchedEffect(current) { if (current != null) { kotlinx.coroutines.delay(HouseholdListSyncState.NOTICE_MS); toast.clear() } }
  when {
    current != null -> Row(Modifier.fillMaxWidth().background(palette.surface2, RoundedCornerShape(16.dp))
        .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(current.first.text, color = palette.text, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 2,
          overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      current.first.undo?.let { undo ->
        ApprovedHomeTextButton("Undo") { context.runListCommand(toast) { c, s, now -> c.undo(s, undo, now) } }
      }
    }
    notice != null -> Text(notice.text, color = palette.text, fontSize = 20.sp, lineHeight = 26.sp,
        maxLines = HouseholdListCardLayout.NOTICE_LINES, overflow = TextOverflow.Ellipsis)
    else -> HouseholdSyncLine(view.status)
  }
}

@Composable
private fun SkeletonRow(height: Dp) {
  val palette = LocalApprovedPalette.current
  Row(Modifier.fillMaxWidth().height(height), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(palette.surface2))
    Box(Modifier.height(22.dp).fillMaxWidth(0.6f).clip(RoundedCornerShape(8.dp)).background(palette.surface2))
  }
}

/**
 * A tick takes its row away and the next item slides under the finger, so for [HOLD_MS] after a tick
 * the card takes no other tap: a double tap ticks one item. Undo is not held back. Times are uptime.
 */
internal class HouseholdListTapGuard {
  private var tickedAt: Long? = null

  fun allows(nowMs: Long): Boolean = tickedAt.let { it == null || nowMs - it >= HOLD_MS }

  /** True when this tap may tick; an ignored tap doesn't make the wait longer. */
  fun tick(nowMs: Long): Boolean = allows(nowMs).also { if (it) tickedAt = nowMs }

  companion object { const val HOLD_MS = 400L }
}

/** Widget kind id the integrator adds to [HomeWidgetStore] (sizes: 1×2 Tall default, 1×1 Small). */
internal object HouseholdListWidgetKind {
  const val KIND = "householdlist"
  const val TITLE = "Household list"
}
