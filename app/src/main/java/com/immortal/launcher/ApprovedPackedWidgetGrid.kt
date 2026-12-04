/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.MutatePriority
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.CollectionInfo
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

/**
 * Short swipes scroll; held drags move a card to the slot under it, committing only on release.
 * [fixed] carries exact free-placement positions; null packs [spans] in order. [canDrop]/[onDrop]
 * take a slot column (0–3) and slot row (0–1) on this page.
 */
@Composable
internal fun ApprovedPackedWidgetGrid(
    widgets: List<HomeWidgetStore.HomeWidget>,
    spans: List<ApprovedWidgetPacking.Span>,
    fixed: List<ApprovedWidgetPacking.Placement>?,
    editMode: Boolean,
    modifier: Modifier,
    canDrop: (key: String, column: Int, row: Int) -> Boolean,
    onDrop: (key: String, column: Int, row: Int) -> Unit,
    /** Drawn above the cards with the grid's own geometry: empty-slot outlines, add drafts, rings. */
    decor: (@Composable BoxScope.(ApprovedSlotGeometry) -> Unit)? = null,
    /** (widget, cell, span, card drag = hold then drag, grip drag = immediate) */
    /** Upright Mini fold: half-rows of the left half an overlay occupies (a shared note's slot). */
    reservedLeftHalfRows: Int = 0,
    content: @Composable (HomeWidgetStore.HomeWidget, Modifier, ApprovedWidgetPacking.Span, Modifier, Modifier) -> Unit,
) {
  val placements = remember(spans, fixed) { fixed ?: ApprovedWidgetPacking.pack(spans) }
  val layoutClass = currentLayoutClass()
  val latestDrop = rememberUpdatedState(onDrop)
  val latestCanDrop = rememberUpdatedState(canDrop)
  val scroll = rememberScrollState()
  val dragState = remember { ApprovedWidgetDragState() }
  var preview by remember { mutableStateOf<ApprovedWidgetDragState.Snapshot?>(null) }
  val draggedKey by remember { derivedStateOf { preview?.key } }
  var dragOwner by remember { mutableStateOf<Any?>(null) }
  // Page activation only controls editing gestures. Normal paging reuses the packed grid.
  val pageActive = editMode && LocalApprovedLauncherPageActive.current && LocalApprovedWidgetPageInput.current
  var viewportCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
  fun resetDrag() { dragState.reset(); preview = null; dragOwner = null }
  fun cancelDrag(owner: Any) {
    if (dragState.isOwner(owner)) {
      dragState.cancel(owner)
      preview = null
      dragOwner = null
    }
  }
  // Capture the unscrolled container, not coordinates of a node with verticalScroll.
  BoxWithConstraints(modifier.onGloballyPositioned { viewportCoordinates = it }) {
    val density = LocalDensity.current
    // Halved from 24dp on request: tighter grid, larger cards (Home v2 space).
    val gap = 12.dp
    // Compact windows fold or floor the grid (CompactWidgetGrid); LARGE keeps the exact 4 × 4 division.
    val compactGeometry = if (!layoutClass.compact) null else remember(layoutClass, editMode, placements,
        maxWidth, maxHeight, reservedLeftHalfRows) {
      CompactWidgetGrid.geometry(layoutClass, editMode, placements, maxWidth.value, maxHeight.value, gap.value,
          reservedLeftHalfRows)
    }
    // Portal+ Customize: a drag held at the screen edge is carried to the next page (HomeWidgetCarry).
    val carry = LocalHomeWidgetCarry.current?.takeIf { compactGeometry == null && editMode && it.offered }
    val ghostLayer = rememberGraphicsLayer()
    val carryBand = with(LocalDensity.current) { HomeCarryRules.EDGE_BAND_DP.dp.toPx() }
    val foldOffset = compactGeometry?.foldOffset ?: 0
    val folded = compactGeometry?.folded == true
    val column = if (compactGeometry == null) ((maxWidth - gap * 3) / 4).coerceAtLeast(1.dp) else compactGeometry.columnDp.dp
    val row = if (compactGeometry == null) ((maxHeight - gap * 3) / 4).coerceAtLeast(1.dp) else compactGeometry.halfRowDp.dp
    // What is drawn: the 4-column placements, or their 2-column fold on the upright Mini.
    val shown = remember(placements, folded, foldOffset) {
      if (folded) placements.map { CompactWidgetGrid.fold(it, foldOffset) } else placements
    }
    // The compact widget scale: cards (not hosted app widgets) lay out in a slightly denser dp space.
    val cardDensity = if (!layoutClass.compact) null else remember(density, layoutClass, folded) {
      androidx.compose.ui.unit.Density(density.density * CompactWidgetGrid.cardScale(layoutClass, folded),
          density.fontScale)
    }
    val columnStep = with(density) { (column + gap).toPx() }
    val rowStep = with(density) { (row + gap).toPx() }
    val gapPx = with(density) { gap.toPx() }
    val widthPx = with(density) { maxWidth.toPx() }
    val viewportHeightPx = with(density) { maxHeight.toPx() }
    val edgeBandPx = with(density) { 64.dp.toPx() }
    val maxScrollSpeedPx = with(density) { 480.dp.toPx() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val bounds = remember(widgets, shown, columnStep, rowStep, widthPx, gapPx, rtl) {
      shown.map {
        val width = (it.columns * columnStep - gapPx).roundToInt().coerceAtLeast(1)
        val logicalLeft = (it.column * columnStep).roundToInt()
        ApprovedWidgetDragState.Bounds(widgets[it.index].key,
            (if (rtl) widthPx.roundToInt() - logicalLeft - width else logicalLeft).toFloat(),
            (it.row * rowStep).roundToInt().toFloat(), width.toFloat(),
            (it.rows * rowStep - gapPx).roundToInt().coerceAtLeast(1).toFloat())
      }
    }
    fun publishPreview() { preview = dragState.snapshot(scroll.value.toFloat(), bounds) }
    /** The slot (column, slot row) the dragged card's top-left snaps to, clamped onto the page. */
    fun targetSlot(snapshot: ApprovedWidgetDragState.Snapshot): Pair<Int, Int>? {
      val index = widgets.indexOfFirst { it.key == snapshot.key }.takeIf { it >= 0 } ?: return null
      val placement = placements.firstOrNull { it.index == index } ?: return null
      val source = bounds.firstOrNull { it.key == snapshot.key } ?: return null
      val left = source.left + snapshot.translationX
      val logicalLeft = if (rtl) widthPx - left - source.width else left
      val column = (logicalLeft / columnStep).roundToInt().coerceIn(0, 4 - placement.columns)
      val halfRow = ((source.top + snapshot.translationY) / rowStep).roundToInt()
      val row = (halfRow / 2f).roundToInt().coerceIn(0, ((4 - placement.rows) / 2).coerceAtLeast(0))
      return column to row
    }
    /** The edge dwell fired: snapshot the card, hand it to the widget area, stop this page's drag. */
    suspend fun handOver(carry: HomeWidgetCarry, snap: ApprovedWidgetDragState.Snapshot, nowMs: Long, owner: Any): Boolean {
      val area = carry.area?.takeIf { it.isAttached } ?: return false
      val viewport = viewportCoordinates?.takeIf { it.isAttached } ?: return false
      val inArea = area.localPositionOf(viewport, Offset(snap.pointerX, snap.pointerY))
      val direction = carry.dwell.feed(inArea.x, area.size.width.toFloat(), carryBand, nowMs,
          carry.canTurn(-1), carry.canTurn(1))
      if (direction == 0) return false
      val index = widgets.indexOfFirst { it.key == snap.key }.takeIf { it >= 0 } ?: return false
      val placement = placements.firstOrNull { it.index == index } ?: return false
      val source = bounds.firstOrNull { it.key == snap.key } ?: return false
      val ghost = runCatching { ghostLayer.toImageBitmap() }
          .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
      val grab = Offset(snap.pointerX - (source.left + snap.translationX),
          snap.pointerY - (source.top + snap.translationY - scroll.value))
      val origin = area.localPositionOf(viewport, Offset(0f, -scroll.value.toFloat()))
      val carried = HomeWidgetCarry.Carried(snap.key, customWidgetLabel(widgets[index].kind), placement.columns,
          placement.rows, ghost, grab, HomeWidgetCarry.Geometry(origin.x, origin.y, columnStep, rowStep, gapPx),
          fromPage = -1)
      if (!carry.begin(carried, inArea, direction)) return false
      cancelDrag(owner)
      return true
    }
    // Invalidation is synchronous with composition disposal, including retained inactive pages.
    DisposableEffect(editMode, pageActive, widgets, bounds, viewportHeightPx) {
      resetDrag()
      onDispose { resetDrag() }
    }
    val activeOwner = dragOwner
    LaunchedEffect(activeOwner, editMode, pageActive, widgets, bounds, viewportHeightPx) {
      val owner = activeOwner ?: return@LaunchedEffect
      try {
        // One frame loop per active drag. UserInput also stops a pre-existing scroll fling.
        scroll.scroll(MutatePriority.UserInput) {
          var previousFrame = withFrameNanos { it }
          while (isActive && dragState.isOwner(owner)) {
            val frame = withFrameNanos { it }
            if (!dragState.isOwner(owner)) break
            val current = dragState.snapshot(scroll.value.toFloat(), bounds) ?: break
            val delta = ApprovedWidgetDragState.edgeScrollDelta(current.pointerY,
                viewportHeightPx, edgeBandPx, maxScrollSpeedPx,
                ((frame - previousFrame) / 1_000_000_000.0).toFloat(),
                scroll.value.toFloat(), scroll.maxValue.toFloat())
            previousFrame = frame
            if (delta != 0f) scrollBy(delta)
            publishPreview()
            if (carry != null && handOver(carry, current, frame / 1_000_000L, owner)) break
          }
        }
      } finally {
        cancelDrag(owner)
      }
    }
    val rowCount = maxOf(4, shown.maxOfOrNull { it.row + it.rows } ?: 0)
    val height = row * rowCount + gap * (rowCount - 1)
    // The drag preview changes every frame; the drop target only when the card crosses into another
    // cell. Deriving it keeps the per-frame preview out of composition (the ghost moves in its
    // graphicsLayer), and the fit check (HomeSlots.moveForEditing) runs once per new target.
    val latestTargetSlot = rememberUpdatedState<(ApprovedWidgetDragState.Snapshot) -> Pair<Int, Int>?> { targetSlot(it) }
    val dropTarget = remember {
      derivedStateOf {
        preview?.let { snap -> latestTargetSlot.value(snap)?.let { ApprovedDropTarget(snap.key, it.first, it.second) } }
      }
    }
    val dropValidity = remember(widgets, canDrop) { ApprovedDropValidity() }
    Box(Modifier.fillMaxSize().verticalScroll(scroll)) {
      DropTargetOutline(dropTarget, height) { target ->
        val index = widgets.indexOfFirst { it.key == target.key }
        val placement = placements.firstOrNull { it.index == index } ?: return@DropTargetOutline null
        val fits = dropValidity.fits(target) { key, column, row -> latestCanDrop.value(key, column, row) }
        val width = placement.columns * columnStep - gapPx
        val logicalLeft = target.column * columnStep
        DropOutline(fits, left = if (rtl) widthPx - logicalLeft - width else logicalLeft,
            top = target.row * 2 * rowStep, width = width, height = placement.rows * rowStep - gapPx)
      }
      Layout(
          // A grid to accessibility services: rows of half-height slots across the drawn columns.
          modifier = Modifier.fillMaxWidth().height(height)
              .semantics { collectionInfo = CollectionInfo(rowCount, if (folded) 2 else 4) },
          content = {
            widgets.forEachIndexed { index, widget ->
              key(widget.key) {
                val placement = placements[index]
                val cellSpan = ApprovedWidgetPacking.Span(placement.columns, placement.rows)
                val dragging = draggedKey == widget.key
                var cardCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                var gripCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                /**
                 * One drag path, two triggers: the card starts after a long press (so taps and page
                 * swipes still work); the grip starts as soon as the finger moves, with no hold.
                 */
                fun widgetDrag(coordinates: () -> LayoutCoordinates?, immediate: Boolean): Modifier =
                    Modifier.pointerInput(widget.key, editMode, pageActive, widgets, placement, bounds,
                        viewportHeightPx, immediate) {
                  var owner = Any()
                  fun viewportPoint(local: Offset): ApprovedWidgetDragState.Point? {
                    val viewport = viewportCoordinates?.takeIf { it.isAttached } ?: return null
                    val handle = coordinates()?.takeIf { it.isAttached } ?: return null
                    // The handle scrolls AND translates with the ghost. Its local position is
                    // not a stable drag accumulator; convert the actual pointer to the viewport.
                    val point = viewport.localPositionOf(handle, local)
                    return ApprovedWidgetDragState.Point(point.x, point.y)
                  }
                  val onStart: (Offset) -> Unit = { local ->
                    owner = Any() // A new token for each held gesture, not just each detector.
                    viewportPoint(local)?.let { point ->
                      if (dragState.start(owner, bounds[index], point, scroll.value.toFloat())) {
                        dragOwner = owner
                        publishPreview()
                      }
                    }
                  }
                  val onEnd: () -> Unit = {
                    if (dragState.isOwner(owner)) {
                      val target = dragState.snapshot(scroll.value.toFloat(), bounds)?.let(::targetSlot)
                      dragState.finish(owner, scroll.value.toFloat(), bounds)
                      resetDrag()
                      if (target != null) latestDrop.value(widget.key, target.first, target.second)
                    }
                  }
                  val onDrag: (androidx.compose.ui.input.pointer.PointerInputChange, Offset) -> Unit = { change, _ ->
                    if (dragState.isOwner(owner)) {
                      change.consume()
                      val point = viewportPoint(change.position)
                      if (point == null) cancelDrag(owner)
                      else if (dragState.move(owner, point)) publishPreview()
                    }
                  }
                  try {
                    if (immediate) detectDragGestures(onDragStart = onStart, onDragEnd = onEnd,
                        onDragCancel = { cancelDrag(owner) }, onDrag = onDrag)
                    else detectDragGesturesAfterLongPress(onDragStart = onStart, onDragEnd = onEnd,
                        onDragCancel = { cancelDrag(owner) }, onDrag = onDrag)
                  } finally { cancelDrag(owner) }
                }
                val editing = editMode && pageActive
                val drag = if (!editing) Modifier else Modifier
                    .onGloballyPositioned { cardCoordinates = it }.then(widgetDrag({ cardCoordinates }, false))
                val grip = if (!editing) Modifier else Modifier
                    .onGloballyPositioned { gripCoordinates = it }.then(widgetDrag({ gripCoordinates }, true))
                val drawn = shown[index]
                val cardContent = @Composable { content(widget, Modifier.fillMaxSize().zIndex(if (dragging) 1f else 0f)
                    .semantics {
                      collectionItemInfo = CollectionItemInfo(drawn.row, drawn.rows, drawn.column, drawn.columns)
                    }
                    .graphicsLayer {
                      translationX = preview?.takeIf { it.key == widget.key }?.translationX ?: 0f
                      translationY = preview?.takeIf { it.key == widget.key }?.translationY ?: 0f
                      alpha = if (preview?.key == widget.key) .88f else 1f
                    }
                    // Only the card being dragged records itself, for the carried snapshot.
                    .then(if (carry != null && dragging) Modifier.drawWithContent {
                      ghostLayer.record { this@drawWithContent.drawContent() }
                      drawLayer(ghostLayer)
                    } else Modifier),
                    cellSpan, drag, grip) }
                if (cardDensity == null || widget.isAppWidget) cardContent()
                else CompositionLocalProvider(LocalDensity provides cardDensity) { ProvideHearthpaneTouchTargets(cardContent) }
              }
            }
          },
      ) { measurables, constraints ->
        val measured = measurables.mapIndexed { index, measurable ->
          val placement = shown[index]
          measurable.measure(Constraints.fixed(
              (placement.columns * columnStep - gapPx).roundToInt().coerceAtLeast(1),
              (placement.rows * rowStep - gapPx).roundToInt().coerceAtLeast(1)))
        }
        layout(constraints.maxWidth, with(density) { height.roundToPx() }) {
          measured.forEachIndexed { index, placeable ->
            val placement = shown[index]
            placeable.placeRelative((placement.column * columnStep).roundToInt(),
                (placement.row * rowStep).roundToInt())
          }
        }
      }
      if (decor != null) {
        val geometry = remember(column, row, gap, shown, widgets, folded, foldOffset) {
          ApprovedSlotGeometry(column, row, gap,
              shown.associate { widgets[it.index].key to it }, if (folded) foldOffset else null)
        }
        Box(Modifier.fillMaxWidth().height(height)) { decor(geometry) }
      }
    }
  }
}

/** Where the outline of the dragged card's drop slot goes, and whether the card fits there. */
private data class DropOutline(val fits: Boolean, val left: Float, val top: Float, val width: Float, val height: Float)

/** Reads the drop target in its own scope, so only this outline recomposes when the target changes. */
@Composable
private fun DropTargetOutline(
    target: State<ApprovedDropTarget?>,
    height: Dp,
    outlineOf: (ApprovedDropTarget) -> DropOutline?,
) {
  val outline = target.value?.let(outlineOf) ?: return
  val color = if (outline.fits) ApprovedHomePalette.Accent else androidx.compose.ui.graphics.Color(0xFFE5484D)
  androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(height)) {
    drawRoundRect(color, topLeft = androidx.compose.ui.geometry.Offset(outline.left, outline.top),
        size = androidx.compose.ui.geometry.Size(outline.width, outline.height),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx()),
        style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
  }
}

/**
 * The packed grid's cell geometry for overlays. Offsets are layout-direction aware, matching the
 * grid's own `placeRelative`, so overlays line up with cards in RTL too.
 */
internal class ApprovedSlotGeometry(
    private val column: Dp,
    private val halfRow: Dp,
    private val gap: Dp,
    private val placements: Map<String, ApprovedWidgetPacking.Placement>,
    /** The upright Mini's 2-column fold offset: logical 4-column cells move with [CompactWidgetGrid.foldCell]. */
    private val foldOffset: Int? = null,
) {
  /** One slot's size (1 column × 2 half-rows). */
  val slotSize: DpSize get() = DpSize(column, halfRow * 2 + gap)

  /** A cell given in the slot model's 4-column coordinates. */
  fun cell(column: Int, halfRow: Int, columns: Int, halfRows: Int): Modifier {
    val (c, r) = if (foldOffset != null) CompactWidgetGrid.foldCell(column, halfRow, foldOffset) else column to halfRow
    return drawn(c, r, columns, halfRows)
  }

  private fun drawn(column: Int, halfRow: Int, columns: Int, halfRows: Int): Modifier =
      Modifier.offset(x = (this.column + gap) * column, y = (this.halfRow + gap) * halfRow)
          .size((this.column + gap) * columns - gap, (this.halfRow + gap) * halfRows - gap)

  fun slot(slot: HomeWidgetStore.Slot, span: Pair<Int, Int>): Modifier =
      HomePresentation.slotSpan(span.first, span.second).let { cell(slot.column, slot.row * 2, it.columns, it.rows) }

  /** The placements are already drawn coordinates (folded or not). */
  fun widget(key: String): Modifier? = placements[key]?.let { drawn(it.column, it.row, it.columns, it.rows) }
}
