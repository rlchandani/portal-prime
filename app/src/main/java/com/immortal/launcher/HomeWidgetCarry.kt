/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Carrying a widget to another Home page (owner-approved mock h5, 2026-12-04). A drag that dwells at
 * the screen edge is handed from its page's grid to the widget area: the grid stops (its card goes
 * home), the area turns the page and keeps the card under the finger as a snapshot, outlines where it
 * fits, and drops it on release through the same [HomeSlots.moveForEditing] save as every move.
 * Portal+ (non-compact, touch) Customize only; elsewhere the Move dialog remains.
 */
internal class HomeWidgetCarry {
  /** Grid geometry in the widget area's coordinates (identical on every page). */
  data class Geometry(val gridLeft: Float, val gridTop: Float, val columnStep: Float, val rowStep: Float, val gapPx: Float)

  data class Carried(
      val key: String,
      val label: String,
      val columns: Int,
      val halfRows: Int,
      val ghost: ImageBitmap?,
      /** Finger position inside the card when it was lifted. */
      val grab: Offset,
      val geometry: Geometry,
      val fromPage: Int,
  )

  /** One move or, with the key [removed], one removal. Undo puts [before] back, and only while [after] is the saved layout. */
  data class Undo(val before: List<HomeWidgetStore.HomeWidget>, val after: List<HomeWidgetStore.HomeWidget>,
      val label: String, val page: Int, val removed: String? = null) {
    val text: String get() = if (removed != null) "$label removed" else "$label moved to page ${page + 1}"

    /** The page a removed widget is on once it is back; null for a move. */
    val returnsTo: Int? get() = removed?.let { HomePresentation.pageOf(before, it) }

    /**
     * Customize ended with the layout [saved] and closed the pages emptied in it ([closed], null: there were none). Undo
     * now brings back the page this widget left as well, but no page that an edit before this one emptied: with Customize
     * over, nothing would close that. [kept]: the gaps the household means to have ([HomePageGaps]).
     */
    fun afterClosing(saved: List<HomeWidgetStore.HomeWidget>, closed: HomeSlots.ClosedPages?, kept: Set<Int>): Undo =
        if (after != saved) this
        else copy(before = HomeSlots.closeEmptyPages(before, kept)?.widgets ?: before,
            after = closed?.widgets ?: after, page = closed?.pageNow(page) ?: page)

    companion object {
      /** For taking [widget] off [before]. Null for another app's widget: Android has given up its id, so it can't come back. */
      fun ofRemoval(before: List<HomeWidgetStore.HomeWidget>, widget: HomeWidgetStore.HomeWidget): Undo? {
        if (widget.isAppWidget || before.none { it.key == widget.key }) return null
        return Undo(before, HomeWidgetStore.without(before, widget.key), customWidgetLabel(widget.kind),
            HomePresentation.pageOf(before, widget.key) ?: 0, removed = widget.key)
      }
    }
  }

  /** Customize on Portal+ with nothing placing: the only time a drag may be carried. Read by the grids. */
  var offered by mutableStateOf(false)
  var carried by mutableStateOf<Carried?>(null)
  /** The finger in the widget area's coordinates while carrying. */
  var pointer by mutableStateOf(Offset.Zero)
  var undo by mutableStateOf<Undo?>(null)
  /** Set by the widget area every composition: the area's coordinates and its page turn. */
  var area: LayoutCoordinates? = null
  var turnPage: (direction: Int) -> Boolean = { false }
  var canTurn: (direction: Int) -> Boolean = { false }
  val dwell = HomeCarryRules.EdgeDwell()

  /** The grid hands its drag over; returns false when the area can't take it (no page that way). */
  fun begin(carried: Carried, pointerInArea: Offset, direction: Int): Boolean {
    if (this.carried != null) return false
    this.carried = carried
    pointer = pointerInArea
    dwell.reset()
    if (!turnPage(direction)) { this.carried = null; return false }
    return true
  }
}

/**
 * Provided once by the touch widget area, the same object for its lifetime; [HomeWidgetCarry.offered] says
 * when carrying applies. Never flip this local's value: a static local's change recomposes every page and
 * widget below it, which is what Customize ↔ Done measured (+18 ms worst frame, 2026-12-04).
 */
internal val LocalHomeWidgetCarry = staticCompositionLocalOf<HomeWidgetCarry?> { null }

/** The carried card, where it fits on the page under it, and the Undo pill after a move or a removal. */
@Composable
internal fun BoxScope.HomeWidgetCarryOverlay(
    carry: HomeWidgetCarry, widgets: List<HomeWidgetStore.HomeWidget>, page: Int, settled: Boolean,
    onUndo: (HomeWidgetCarry.Undo) -> Unit,
) {
  val carried = carry.carried
  val density = LocalDensity.current
  if (carried != null) {
    val g = carried.geometry
    if (settled) {
      val spots = androidx.compose.runtime.remember(widgets, carried.key, page) {
        HomeSlots.freeSpotsForEditing(widgets, carried.key).filter { it.page == page }
      }
      val hovered = HomeCarryRules.dropSlot(carry.pointer.x - carried.grab.x - g.gridLeft,
          carry.pointer.y - carried.grab.y - g.gridTop, g.columnStep, g.rowStep, carried.columns, carried.halfRows, page, spots)
      spots.forEach { spot ->
        val on = spot == hovered
        val w = carried.columns * g.columnStep - g.gapPx
        val h = carried.halfRows * g.rowStep - g.gapPx
        Box(Modifier.absoluteOffset { IntOffset((g.gridLeft + spot.column * g.columnStep).roundToInt(),
            (g.gridTop + spot.row * 2 * g.rowStep).roundToInt()) }
            .size(with(density) { w.toDp() }, with(density) { h.toDp() })
            .clip(RoundedCornerShape(26.dp))
            .background(Color.White.copy(alpha = if (on) .10f else .04f))
            .border(if (on) 3.dp else 2.dp, Color.White.copy(alpha = if (on) .75f else .40f), RoundedCornerShape(26.dp)))
      }
    }
    val ghost = carried.ghost
    val w = carried.columns * g.columnStep - g.gapPx
    val h = carried.halfRows * g.rowStep - g.gapPx
    val ghostModifier = Modifier.absoluteOffset {
      IntOffset((carry.pointer.x - carried.grab.x).roundToInt(), (carry.pointer.y - carried.grab.y).roundToInt())
    }.size(with(density) { w.toDp() }, with(density) { h.toDp() })
        .graphicsLayer { rotationZ = -2f; scaleX = 1.04f; scaleY = 1.04f; alpha = .96f }
    if (ghost != null) Image(ghost, contentDescription = "Moving ${carried.label}", modifier = ghostModifier)
    else Box(ghostModifier.clip(RoundedCornerShape(26.dp)).background(Color(0xFF2B2B2B)), contentAlignment = Alignment.Center) {
      Text(carried.label, color = Color.White, fontSize = 26.sp)
    }
  }
  val undo = carry.undo
  if (undo != null) {
    // Longer only where Android's accessibility settings ask for more time.
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(undo) {
      delay((accessibility?.calculateRecommendedTimeoutMillis(UNDO_MS, containsText = true, containsControls = true) ?: UNDO_MS)
          .coerceAtMost(UNDO_LIMIT_MS))
      if (carry.undo == undo) carry.undo = null
    }
    Row(Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 18.dp).heightIn(min = 64.dp)
        .clip(RoundedCornerShape(32.dp)).background(Color(0xF21C1E23))
        // A tap beside the button isn't meant for the widget beneath.
        .pointerInput(Unit) { detectTapGestures {} }
        .border(1.dp, Color(0xFF555860), RoundedCornerShape(32.dp)).padding(start = 28.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
      // A long name gives way, never the button.
      Text(undo.text, color = Color.White, fontSize = 23.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite })
      Spacer(Modifier.width(16.dp))
      Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
          .tvFocusable(RoundedCornerShape(24.dp), focusScale = 1f, ringColor = Color.White) { carry.undo = null; onUndo(undo) }
          .padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        Text("Undo", color = Color(0xFFB4DCD0), fontSize = 23.sp)
      }
    }
  }
}

private const val UNDO_MS = 8_000L
/** Old Androids answer "without end" while a screen reader is on. */
private const val UNDO_LIMIT_MS = 60_000L
