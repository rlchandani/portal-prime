/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.compose.ui.graphics.toArgb

/**
 * The tap-to-talk Jarvis orb, as a plain Canvas [View] — the proven overlay recipe used by [WakeListeningDotView],
 * because a [androidx.compose.ui.platform.ComposeView] added via `addContentView` into the Home launcher is occluded
 * by Home's own full-screen content and never composites or receives touch. A single View over the content frame
 * draws and is hit-tested just like the ember listening dot, which works.
 *
 * It draws a soft ember glow, a frosted-glass pill ([CcDark] glass + hairline edge) and an amber dot ([HearthpaneMark]
 * ember), plus a breathing ring while the wake word is being heard. A tap plays a brief scale pulse and opens Jarvis's
 * companion card via [JarvisHandoff.launch] — the same path a wake uses, minus the pre-recorded command.
 */
internal class JarvisOrbView(context: Context, private val dimmed: Boolean) : View(context) {
  private val density = context.resources.displayMetrics.density
  private val dotPx = DOT_DP * density
  private val backdropR = BACKDROP_DP * density / 2f
  private val edgePx = EDGE_DP * density

  private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
  private val glassFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CcDark.glass.toArgb() }
  private val glassEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE; strokeWidth = edgePx; color = CcDark.cardEdge.toArgb()
  }
  private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
  private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE; strokeWidth = RING_STROKE_DP * density; color = HearthpaneMark.Ember.toArgb()
  }

  /** 0 at rest; a ValueAnimator breathes it 0→1 only while listening, so an idle orb never animates. */
  private var ringPhase = 0f
  private var ringAnim: ValueAnimator? = null

  init {
    contentDescription = CONTENT_DESCRIPTION
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    isClickable = true
    isFocusable = true
    if (dimmed) alpha = DREAM_ALPHA
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    val cx = w / 2f
    val top = h / 2f - dotPx / 2f
    dot.shader = LinearGradient(0f, top, 0f, top + dotPx,
        HearthpaneMark.EmberLight.toArgb(), HearthpaneMark.Ember.toArgb(), Shader.TileMode.CLAMP)
    val glowR = backdropR * HearthpaneMark.GLOW_REACH
    val glowColor = HearthpaneMark.EmberLight.copy(alpha = HearthpaneMark.GLOW_ALPHA).toArgb()
    glow.shader = RadialGradient(cx, h / 2f, glowR, glowColor, 0, Shader.TileMode.CLAMP)
  }

  override fun onDraw(canvas: Canvas) {
    val cx = width / 2f
    val cy = height / 2f
    val glowR = backdropR * HearthpaneMark.GLOW_REACH
    canvas.drawCircle(cx, cy, glowR, glow)
    if (ringPhase > 0f) {
      val p = ringPhase
      ring.alpha = ((1f - p) * 0.55f * 255f).toInt()
      canvas.drawCircle(cx, cy, backdropR * (1f + p * 0.45f), ring)
    }
    canvas.drawCircle(cx, cy, backdropR, glassFill)
    canvas.drawCircle(cx, cy, backdropR - edgePx / 2f, glassEdge)
    canvas.drawCircle(cx, cy, dotPx / 2f, dot)
  }

  /** The detector started or stopped listening ([HearthpaneWake.listening]); breathe the ring only while it is. */
  fun setListening(listening: Boolean) {
    if (listening && ringAnim == null) {
      ringAnim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = RING_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = DecelerateInterpolator()
        addUpdateListener { ringPhase = it.animatedValue as Float; invalidate() }
        start()
      }
    } else if (!listening) {
      ringAnim?.cancel()
      ringAnim = null
      ringPhase = 0f
      invalidate()
    }
  }

  override fun onDetachedFromWindow() {
    ringAnim?.cancel()
    ringAnim = null
    super.onDetachedFromWindow()
  }

  override fun performClick(): Boolean {
    super.performClick()
    Log.i(TAG, "orb tapped; launching Jarvis")
    animate().scaleX(PULSE_SCALE).scaleY(PULSE_SCALE).setDuration(PULSE_IN_MS)
        .withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(PULSE_OUT_MS).start() }
        .start()
    JarvisHandoff.launch(context)
    return true
  }

  companion object {
    const val TAG = "JarvisOrb"
    const val CONTENT_DESCRIPTION = "Talk to Jarvis"
    /** The visible ember dot — a touch bigger than the top listening dot so it reads as an action, not a status. */
    private const val DOT_DP = 16
    /** The frosted-glass pill around the dot. */
    private const val BACKDROP_DP = 44
    /** The box the orb is centred in; leaves room for the glow to fade out and the pulse to scale into. */
    const val BOX_DP = 72
    /** Inset of that box from the true bottom-end corner — below Home's own status glyph, which sits higher up the edge. */
    const val INSET_DP = 20
    private const val EDGE_DP = 1
    private const val RING_STROKE_DP = 2
    private const val DREAM_ALPHA = .5f
    private const val PULSE_SCALE = 1.16f
    private const val PULSE_IN_MS = 120L
    private const val PULSE_OUT_MS = 260L
    private const val RING_MS = 1300L

    /** The content-frame layout params: the orb's box, pinned in the true bottom-end corner. */
    fun layoutParams(context: Context): FrameLayout.LayoutParams {
      val density = context.resources.displayMetrics.density
      val box = (BOX_DP * density).toInt()
      val inset = (INSET_DP * density).toInt()
      return FrameLayout.LayoutParams(box, box, Gravity.BOTTOM or Gravity.END)
          .apply { setMargins(0, 0, inset, inset) }
    }
  }
}
