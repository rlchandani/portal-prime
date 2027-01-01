/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The measures (dp) of the lamp's panel once it has "Off in". The panel is drawn from these numbers, so the row is in
 * sight as soon as the panel opens, also on the small Portal held sideways. Pure.
 */
internal data class LampPanelFit(
    val padding: Int,
    /** Between the parts of the panel. */
    val gap: Int,
    /** Between "Off in" and its choices. */
    val inner: Int,
    /** The name of a slider and its number share a row. */
    val sliderInTwoRows: Boolean,
) {
  /** With both sliders, so the panel doesn't change its measures when the red light goes on. */
  fun heightDp(fontScale: Float): Float {
    val button = maxOf(TARGET, BUTTON_TEXT * fontScale + BUTTON_PADDING)
    val label = LABEL * fontScale
    val slider = if (sliderInTwoRows) button + TARGET else label + SLIDER_GAP + button + SLIDER_GAP + TARGET
    return 2 * padding + 2 * slider + 3 * gap + button + label + inner + button
  }

  companion object {
    private const val TARGET = 68f
    private const val BUTTON_TEXT = 32f
    private const val BUTTON_PADDING = 32f
    private const val LABEL = 32f
    private const val SLIDER_GAP = 12f

    val ROOMY = LampPanelFit(padding = 32, gap = 24, inner = 12, sliderInTwoRows = false)
    /** Leaves about 19 dp on the small Portal held sideways with text at 1.3, for a font that is a little higher than ours. */
    val TIGHT = LampPanelFit(padding = 16, gap = 10, inner = 4, sliderInTwoRows = true)

    /** Roomy wherever all of it fits into [availableDp], and always without "Off in" ([offIn] null): that panel stays as it was. */
    fun of(offIn: Int?, availableDp: Float, fontScale: Float): LampPanelFit =
        if (offIn == null || ROOMY.heightDp(fontScale) <= availableDp) ROOMY else TIGHT
  }
}
