/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * View-independent Gallery placement. Only geometry is allocated; no image work or timers.
 * Overlay search visits at most 32 obstacles and retains at most 16 candidate rectangles.
 */
internal object SlideshowPresentationPolicy {
  const val MAX_OCCLUSIONS = 32
  private const val MAX_CANDIDATES = 16

  /** Gallery reserves matte space for metadata; a full-width shade would darken the print. */
  fun needsPhotoScrim(mode: String): Boolean =
      mode != ScreensaverConfig.MODE_GALLERY_PRINT && mode != ScreensaverConfig.MODE_GALLERY_SPREAD

  /**
   * Framed Print keeps a centered photo in a dark room. Its CSS frame adds 56 CSS pixels per
   * side; include the maximum 1.06 photo motion as well. Keep the existing shade whenever an
   * overlay could touch that conservative envelope, or its geometry is not known yet.
   */
  fun framedOverlaysNeedScrim(
      viewportWidth: Int, viewportHeight: Int, density: Float,
      occupied: List<Bounds>?,
  ): Boolean {
    if (viewportWidth <= 0 || viewportHeight <= 0 || !density.isFinite() || density <= 0f ||
        occupied == null || occupied.size > MAX_OCCLUSIONS) return true
    // The photo scales inside its fixed frame. Reserve whichever extends farther: the
    // pale mat/frame itself, or the moving print when its maximum scale overflows the mat.
    val photoHalfWidth = kotlin.math.ceil(viewportWidth * .60 / density) * density * .5
    val photoHalfHeight = kotlin.math.ceil(viewportHeight * .72 / density) * density * .5
    val halfWidth = maxOf(photoHalfWidth + 56 * density.toDouble(), photoHalfWidth * 1.06)
    val halfHeight = maxOf(photoHalfHeight + 56 * density.toDouble(), photoHalfHeight * 1.06)
    val left = viewportWidth * .5 - halfWidth
    val right = viewportWidth * .5 + halfWidth
    val top = viewportHeight * .5 - halfHeight
    val bottom = viewportHeight * .5 + halfHeight
    return occupied.any { area ->
      area.left >= area.right || area.top >= area.bottom ||
          (area.left <= right && area.right >= left && area.top <= bottom && area.bottom >= top)
    }
  }

  data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
  }
  data class Plan(val area: Bounds, val path: SlideshowGeometry.Motion)

  /** Clock buckets are measured in window pixels; calendar bounds already belong to the root. */
  fun paperOcclusions(
      rootWindowX: Int, rootWindowY: Int, windowAreas: List<Bounds>, localAreas: List<Bounds>,
  ): List<Bounds> {
    val window = windowAreas.take(MAX_OCCLUSIONS + 1).map { area ->
      Bounds(area.left - rootWindowX, area.top - rootWindowY,
          area.right - rootWindowX, area.bottom - rootWindowY)
    }
    return window + localAreas.take((MAX_OCCLUSIONS + 1 - window.size).coerceAtLeast(0))
  }

  fun galleryPrint(
      imageWidth: Int, imageHeight: Int, viewportWidth: Int, viewportHeight: Int,
      density: Float = 1f, occupied: List<Bounds> = emptyList(),
      adjustment: SlideshowAdjustment? = null,
  ): Plan {
    if (imageWidth <= 0 || imageHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0) {
      val empty = SlideshowGeometry.Transform(0f, 0f, 0f)
      return Plan(Bounds(0, 0, 0, 0), SlideshowGeometry.Motion(empty, empty, true))
    }
    val viewport = Bounds(0, 0, viewportWidth, viewportHeight)
    val safeDensity = if (density.isFinite() && density > 0f) density.coerceAtMost(4f) else 1f
    fun inset(area: Bounds): Bounds {
      // Four percent of the short edge, capped at 56dp, and always leave a positive viewport.
      val short = minOf(area.width, area.height)
      val margin = minOf((short * .04).toInt(), (56 * safeDensity).toInt(), (short - 1) / 2)
      return Bounds(area.left + margin, area.top + margin, area.right - margin, area.bottom - margin)
    }
    // A normal print has no outer matte, here or at full height (owner review 2026-12-01); only
    // a manually framed print keeps its inset.
    val reserve = adjustment == null
    fun printArea(area: Bounds): Bounds = if (reserve) area else inset(area)
    fun usefulScale(area: Bounds): Double {
      val print = printArea(area)
      return minOf(print.width.toDouble() / imageWidth, print.height.toDouble() / imageHeight)
    }
    if (reserve && clearAtFullHeight(listOf(imageWidth to imageHeight), listOf(viewport), occupied)) {
      return Plan(viewport, SlideshowGeometry.plan(imageWidth, imageHeight, viewport.width, viewport.height,
          emptyList(), fill = false, motion = false))
    }
    val rank = compareByDescending<Bounds> { usefulScale(it) }
        .thenByDescending { it.width.toLong() * it.height }
    val area = printArea(freeArea(viewport, occupied, rank, reserve))
    val manual = adjustment?.transform(imageWidth, imageHeight, area.width, area.height)
    val path = if (manual != null) SlideshowGeometry.Motion(manual, manual, adjustment.zoom == 1f)
    else SlideshowGeometry.plan(imageWidth, imageHeight, area.width, area.height,
        emptyList(), fill = false, motion = false)
    return Plan(area, path)
  }

  /** Equal tiles in one safe spread; normal presentation always contains the entire photos. */
  fun gallerySpread(
      images: List<Pair<Int, Int>>, viewportWidth: Int, viewportHeight: Int,
      occupied: List<Bounds> = emptyList(),
  ): List<Plan> {
    val sizes = images.take(2)
    if (sizes.isEmpty()) return emptyList()
    if (viewportWidth <= 0 || viewportHeight <= 0 || sizes.any { it.first <= 0 || it.second <= 0 }) {
      val empty = SlideshowGeometry.Transform(0f, 0f, 0f)
      return sizes.map { Plan(Bounds(0, 0, 0, 0), SlideshowGeometry.Motion(empty, empty, true)) }
    }
    val viewport = Bounds(0, 0, viewportWidth, viewportHeight)
    val short = minOf(viewportWidth, viewportHeight)
    val gutter = (short * .02).toInt()
    fun tiles(area: Bounds): List<Bounds> {
      val gap = if (sizes.size == 2) minOf(gutter, (area.width - 2).coerceAtLeast(0)) else 0
      val tileWidth = (area.width - gap) / sizes.size
      return sizes.indices.map { index ->
        val left = area.left + index * (tileWidth + gap)
        Bounds(left, area.top, left + tileWidth, area.bottom)
      }
    }
    val rank = compareByDescending<Bounds> { area ->
      tiles(area).mapIndexed { index, tile ->
        minOf(tile.width.toDouble() / sizes[index].first,
            tile.height.toDouble() / sizes[index].second)
      }.minOrNull() ?: 0.0
    }.thenByDescending { it.width.toLong() * it.height }
    // Like Whole photo, the spread has no outer matte (owner review 2026-12-01): it runs the full
    // height whenever its photos then stay clear of every reservation, else it fills the largest
    // free area edge to edge (a pair is too wide to pass the clock at full height).
    val full = tiles(viewport)
    val chosen = if (clearAtFullHeight(sizes, full, occupied)) full
    else tiles(freeArea(viewport, occupied, rank))
    return chosen.mapIndexed { index, area ->
      Plan(area, SlideshowGeometry.plan(sizes[index].first, sizes[index].second,
          area.width, area.height, emptyList(), fill = false, motion = false))
    }
  }

  /**
   * Whether each image, contained and centred in its [tiles] entry, leaves every reservation
   * uncovered. A missing or excessive reservation list never qualifies, so those layouts keep
   * the bounded search below.
   */
  internal fun clearAtFullHeight(
      images: List<Pair<Int, Int>>, tiles: List<Bounds>, occupied: List<Bounds>,
  ): Boolean {
    if (images.size != tiles.size || occupied.size > MAX_OCCLUSIONS) return false
    return images.indices.all { index ->
      val (iw, ih) = images[index]
      val tile = tiles[index]
      if (iw <= 0 || ih <= 0 || tile.width <= 0 || tile.height <= 0) return@all false
      val scale = minOf(tile.width.toDouble() / iw, tile.height.toDouble() / ih)
      val w = iw * scale
      val h = ih * scale
      val left = tile.left + (tile.width - w) / 2
      val top = tile.top + (tile.height - h) / 2
      occupied.none { area ->
        area.left < area.right && area.top < area.bottom &&
            left < area.right && left + w > area.left && top < area.bottom && top + h > area.top
      }
    }
  }

  /** Shared bounded reservation search for print and spread; impossible reservations fall back. */
  private fun freeArea(
      viewport: Bounds, occupied: List<Bounds>, rank: Comparator<Bounds>,
      reserve: Boolean = true,
  ): Bounds {
    var candidates = listOf(viewport)
    // Manual framing keeps its chosen focus; impossible/excessive reservations keep a usable
    // whole print rather than shrinking it to nothing or walking unbounded metadata.
    if (reserve && occupied.size <= MAX_OCCLUSIONS) {
      occupied.forEach { raw ->
        val obstacle = Bounds(raw.left.coerceIn(0, viewport.right), raw.top.coerceIn(0, viewport.bottom),
            raw.right.coerceIn(0, viewport.right), raw.bottom.coerceIn(0, viewport.bottom))
        if (obstacle.left >= obstacle.right || obstacle.top >= obstacle.bottom) return@forEach
        candidates = candidates.flatMap { area ->
          if (area.left >= obstacle.right || area.right <= obstacle.left ||
              area.top >= obstacle.bottom || area.bottom <= obstacle.top) listOf(area)
          else listOf(
              Bounds(area.left, area.top, area.right, minOf(area.bottom, obstacle.top)),
              Bounds(area.left, maxOf(area.top, obstacle.bottom), area.right, area.bottom),
              Bounds(area.left, area.top, minOf(area.right, obstacle.left), area.bottom),
              Bounds(maxOf(area.left, obstacle.right), area.top, area.right, area.bottom))
              .filter { it.left < it.right && it.top < it.bottom }
        }.distinct().sortedWith(rank).take(MAX_CANDIDATES)
      }
    }
    return candidates.firstOrNull() ?: viewport
  }
}
