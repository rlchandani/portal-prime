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
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
// Gravity/positioning now lives in JarvisOrbHost's WindowManager params.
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

  /** 0 at rest; a ValueAnimator breathes it 0→1 while listening — the continuous "I'm listening" pulse. */
  private var ringPhase = 0f
  private var ringAnim: ValueAnimator? = null
  /** uptime of the last pulse redraw, so the whole-window re-render is throttled to ~[FRAME_MS] (see [setListening]). */
  private var lastInvalidateMs = 0L

  /** The orb's center — the box's bottom-end corner, so the pill hugs the screen edge and waves radiate inward. */
  private var cx = 0f
  private var cy = 0f

  init {
    contentDescription = CONTENT_DESCRIPTION
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    isClickable = true
    isFocusable = true
    if (dimmed) alpha = DREAM_ALPHA
    // Long-press: "Mute Hey Jarvis on this Portal" (owner request 2026-12-04). A tap still talks to Jarvis.
    isLongClickable = true
    setOnLongClickListener { JarvisMuteActivity.open(context); true }
  }

  private var muted = false
  private val mutedMark = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    style = android.graphics.Paint.Style.STROKE
    strokeCap = android.graphics.Paint.Cap.ROUND
    color = android.graphics.Color.argb(230, 255, 255, 255)
  }

  /** Hey Jarvis is muted on this Portal ([com.immortal.launcher.jarvis.wake.WakeMute]): grey dot with a slash. */
  fun setMuted(value: Boolean) {
    if (muted == value) return
    muted = value
    contentDescription = if (value) "Hey Jarvis is muted on this Portal. Talk to Jarvis" else CONTENT_DESCRIPTION
    invalidate()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    // Keep the orb's FULL extent on-screen: pull its center in from the corner by the widest thing it ever draws —
    // the listening ring (RING_MAX_SCALE) under the tap pulse (PULSE_SCALE) — so the glow/waves never clip at the edge.
    val reach = backdropR * RING_MAX_SCALE * PULSE_SCALE
    cx = w - reach
    cy = h - reach
    // Pulse scales around the orb (drawn in the corner), not the box center.
    pivotX = cx
    pivotY = cy
    val top = cy - dotPx / 2f
    dot.shader = LinearGradient(0f, top, 0f, top + dotPx,
        HearthpaneMark.EmberLight.toArgb(), HearthpaneMark.Ember.toArgb(), Shader.TileMode.CLAMP)
    val glowR = backdropR * HearthpaneMark.GLOW_REACH
    val glowColor = HearthpaneMark.EmberLight.copy(alpha = HearthpaneMark.GLOW_ALPHA).toArgb()
    glow.shader = RadialGradient(cx, cy, glowR, glowColor, 0, Shader.TileMode.CLAMP)
  }

  override fun onDraw(canvas: Canvas) {
    val glowR = backdropR * HearthpaneMark.GLOW_REACH
    canvas.drawCircle(cx, cy, glowR, glow)
    if (ringPhase > 0f) {
      val p = ringPhase
      ring.alpha = ((1f - p) * 0.55f * 255f).toInt()
      canvas.drawCircle(cx, cy, backdropR * (1f + p * (RING_MAX_SCALE - 1f)), ring)
    }
    canvas.drawCircle(cx, cy, backdropR, glassFill)
    canvas.drawCircle(cx, cy, backdropR - edgePx / 2f, glassEdge)
    if (!muted) {
      canvas.drawCircle(cx, cy, dotPx / 2f, dot)
      return
    }
    // The dot's paint carries a gradient shader, so dim it by alpha rather than colour.
    val savedAlpha = dot.alpha
    dot.alpha = MUTED_DOT_ALPHA
    canvas.drawCircle(cx, cy, dotPx / 2f, dot)
    dot.alpha = savedAlpha
    val r = backdropR * 0.46f
    mutedMark.strokeWidth = 3f * density
    canvas.drawLine(cx - r, cy - r, cx + r, cy + r, mutedMark)
  }

  /** The detector started or stopped listening ([HearthpaneWake.listening]); breathe the ring only while it is. */
  fun setListening(listening: Boolean) {
    if (listening && ringAnim == null) {
      ringAnim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = RING_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = DecelerateInterpolator()
        addUpdateListener {
          ringPhase = it.animatedValue as Float
          // Throttle redraws to ~FRAME_MS: each invalidate() re-renders the WHOLE Home window (the orb overlays it),
          // which is the real cost. A slow pulse looks smooth at ~30fps, so capping the redraw rate ~halves the CPU
          // while keeping the pulse. The animator still ticks at vsync; we just skip most invalidations.
          val now = SystemClock.uptimeMillis()
          if (now - lastInvalidateMs >= FRAME_MS) { lastInvalidateMs = now; invalidate() }
        }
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

  /**
   * Only the pill (plus a small tap margin) is the orb; touches in the large transparent box around it pass through
   * to the content behind, so the enlarged box never steals taps from the launcher. Returning false on the initial
   * DOWN outside the hit circle hands the whole gesture to the view below.
   */
  override fun onTouchEvent(event: MotionEvent): Boolean {
    val dx = event.x - cx
    val dy = event.y - cy
    val hitR = backdropR + TAP_PADDING_DP * density
    if (dx * dx + dy * dy > hitR * hitR) return false
    return super.onTouchEvent(event)
  }

  /**
   * Whether a screen-coordinate ([rawX]/[rawY] from a MotionEvent) lands on the orb's tappable pill. Lets a host that
   * intercepts touches at the window level (the screensaver's tap-to-exit [dispatchTouchEvent]) route the orb's taps
   * to it instead of dismissing.
   */
  fun hitsScreen(rawX: Float, rawY: Float): Boolean {
    val loc = IntArray(2)
    getLocationOnScreen(loc)
    val dx = rawX - (loc[0] + cx)
    val dy = rawY - (loc[1] + cy)
    val hitR = backdropR + TAP_PADDING_DP * density
    return dx * dx + dy * dy <= hitR * hitR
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
    /** The dot while Hey Jarvis is muted on this Portal: clearly off, still findable. */
    private const val MUTED_DOT_ALPHA = 80
    const val CONTENT_DESCRIPTION = "Talk to Jarvis"
    /** The visible ember dot. */
    private const val DOT_DP = 28
    /** The frosted-glass pill around the dot — the visible, tappable orb. Large for an easy tap target. */
    private const val BACKDROP_DP = 76
    /**
     * The box the orb lives in. Much larger than the pill so the listening ring/glow can radiate up-and-inward from
     * the corner; the orb itself is drawn into the box's bottom-end CORNER (not its center), so a bigger box makes the
     * waves bigger without floating the orb away from the edge. Only the pill area is tappable (see [onTouchEvent]),
     * so the big box never blocks taps on the content behind it.
     */
    const val BOX_DP = 170
    /**
     * Inset of the box's corner from the screen's bottom-end corner. 0 = flush: the orb's pill sits in the true
     * physical corner and its glow/ring radiate inward, with the outward side running off the real screen edge (not
     * clipped at a visible margin inside the screen). The content frame is full-screen, so there is no system margin
     * to fight.
     */
    const val INSET_DP = 0
    /** Touches beyond the pill radius by this much still count as the orb; past it they pass through to content. */
    private const val TAP_PADDING_DP = 10
    private const val EDGE_DP = 1
    private const val RING_STROKE_DP = 3
    private const val DREAM_ALPHA = .5f
    private const val PULSE_SCALE = 1.16f
    private const val PULSE_IN_MS = 120L
    private const val PULSE_OUT_MS = 260L
    /** Pulse period — slower = calmer breath (owner wants it slow). Was 1300; 3000 is a gentle ~3 s radiate. */
    private const val RING_MS = 3000L
    /** Min ms between pulse redraws (~30fps). The pulse re-renders the whole Home window, so this caps that cost. */
    private const val FRAME_MS = 33L
    /** The listening ring's widest radius as a multiple of the pill radius (drives both the draw and the edge inset). */
    private const val RING_MAX_SCALE = 1.45f
    /** How far from the screen's right edge the orb takes touches; content that must stay tappable ends before it. */
    const val TAP_REACH_DP = INSET_DP + BACKDROP_DP / 2f * RING_MAX_SCALE * PULSE_SCALE + BACKDROP_DP / 2f + TAP_PADDING_DP
  }
}
