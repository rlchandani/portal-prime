/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.view.MotionEvent
import com.immortal.launcher.PhotoFrameGesture.Kind
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

/**
 * One finger on the photo while "Swipe photos" is on. A touch that stays within the tap slop is a tap, exactly as
 * without it. A sideways one is followed from there on, and changes the photo when it is let go a quarter of the
 * screen away, or a shorter way at speed; a brush, a second finger or turning back changes nothing. Distances are
 * shares of the screen width. Pure.
 */
internal class PhotoSwipeTracker {
  /** How the touch ended. [speed] is in screen widths per ms, without a sign. */
  data class End(val kind: Kind, val followed: Boolean, val speed: Float = 0f)

  private enum class Phase { IDLE, UNDECIDED, FOLLOWING, IGNORED }
  private data class Sample(val x: Float, val timeMs: Long)

  private var phase = Phase.IDLE
  private var downX = 0f
  private var downY = 0f
  private var downMs = 0L
  private var originX = 0f
  private val recent = ArrayDeque<Sample>()

  fun down(x: Float, y: Float, timeMs: Long) {
    phase = Phase.UNDECIDED
    downX = x; downY = y; downMs = timeMs
    recent.clear()
    recent.addLast(Sample(x, timeMs))
  }

  /** How far the photo should have moved, or null when it doesn't follow this touch. */
  fun move(x: Float, y: Float, timeMs: Long, width: Int): Float? {
    if (phase == Phase.IDLE || phase == Phase.IGNORED || width <= 0) return null
    remember(x, timeMs)
    if (phase == Phase.UNDECIDED) {
      if (PhotoFrameGesture.isTap(x - downX, y - downY)) return null
      if (!sideways(x - downX, y - downY)) { phase = Phase.IGNORED; return null }
      phase = Phase.FOLLOWING
      originX = x // The photo starts from where it is, not from the slop the finger has crossed.
    }
    return (x - originX) / width
  }

  fun up(x: Float, y: Float, timeMs: Long, width: Int): End {
    val ended = phase
    phase = Phase.IDLE
    val dx = x - downX
    val dy = y - downY
    val followed = ended == Phase.FOLLOWING
    if (ended == Phase.UNDECIDED && PhotoFrameGesture.isTap(dx, dy)) return End(Kind.TAP, false)
    if (ended == Phase.IDLE || ended == Phase.IGNORED || width <= 0) return End(Kind.NONE, followed)
    remember(x, timeMs)
    val velocity = velocity(timeMs) / width
    val end = End(Kind.NONE, followed, abs(velocity))
    if (!followed && !sideways(dx, dy)) return end
    if (!changes(dx, velocity, timeMs - downMs, width)) return end
    return end.copy(kind = if (dx < 0) Kind.NEXT else Kind.PREVIOUS)
  }

  /** A second finger, or the touch was taken away: true when the photo was following it. */
  fun cancel(): Boolean {
    val following = phase == Phase.FOLLOWING
    if (phase != Phase.IDLE) phase = Phase.IGNORED
    return following
  }

  private fun sideways(dx: Float, dy: Float): Boolean = abs(dx) > abs(dy) * SIDEWAYS_RATIO

  private fun changes(dx: Float, velocity: Float, heldMs: Long, width: Int): Boolean {
    if (heldMs < BRUSH_MS) return false
    val fast = abs(velocity) >= FLICK_SPEED
    if (fast && sign(velocity) != sign(dx)) return false
    val distance = abs(dx)
    return distance >= width * DRAG_SHARE || (fast && distance >= maxOf(FLICK_MIN_PX, width * FLICK_SHARE))
  }

  private fun remember(x: Float, timeMs: Long) {
    recent.addLast(Sample(x, timeMs))
    while (recent.size > 2 && (recent.size > MAX_SAMPLES || timeMs - recent.first().timeMs > VELOCITY_WINDOW_MS))
        recent.removeFirst()
  }

  /** Pixels per ms over the last moments of the touch; 0 once the finger has rested. */
  private fun velocity(nowMs: Long): Float {
    val first = recent.first()
    val last = recent.last()
    val elapsed = maxOf(nowMs, last.timeMs) - first.timeMs
    return if (elapsed <= 0) 0f else (last.x - first.x) / elapsed
  }

  companion object {
    /** The most a photo moves while there is nothing beside it to bring in (scheduler.js SWIPE_GIVE). */
    const val GIVE = .12f
    private const val SIDEWAYS_RATIO = 1.5f
    private const val DRAG_SHARE = .25f
    private const val FLICK_SHARE = .12f
    private const val FLICK_MIN_PX = 120f
    /** Screen widths per ms: the whole width in two and a half seconds. */
    private const val FLICK_SPEED = .0004f
    /** A touch shorter than this is a sleeve or a passing hand. */
    private const val BRUSH_MS = 60L
    private const val VELOCITY_WINDOW_MS = 100L
    private const val MAX_SAMPLES = 24

    fun give(share: Float): Float = sign(share) * GIVE * (1f - exp(-abs(share) / (GIVE * 2f)))
  }
}

/**
 * Feeds the tracker from the frame's touch stream and passes at most one move per display frame to [follow]. A finger
 * that goes silent (its end was never delivered) is let go after [LOST_MS]; scheduler.js keeps the same rule itself.
 */
internal class PhotoFrameSwipe(
    private val width: () -> Int,
    private val onFrame: (Runnable) -> Unit,
    private val follow: (Float) -> Unit,
    private val release: (PhotoSwipeTracker.End) -> Unit,
    private val later: (Runnable, Long) -> Unit = { _, _ -> },
    private val forget: (Runnable) -> Unit = {},
) {
  private val lost = Runnable { watching = false; cancel() }
  /** [lost] is due; a touch that never moves the photo has no watchdog at all. */
  private var watching = false
  private val tracker = PhotoSwipeTracker()
  private var pending: Float? = null
  private var framePosted = false
  private val frame = Runnable { framePosted = false; flush() }

  fun touch(ev: MotionEvent) {
    when (ev.actionMasked) {
      MotionEvent.ACTION_DOWN -> { cancel(); tracker.down(ev.x, ev.y, ev.eventTime) }
      MotionEvent.ACTION_MOVE -> tracker.move(ev.x, ev.y, ev.eventTime, width())?.let { share ->
        pending = share
        if (!framePosted) { framePosted = true; onFrame(frame) }
      }
      MotionEvent.ACTION_UP -> {
        flush()
        unwatch()
        release(tracker.up(ev.x, ev.y, ev.eventTime, width()))
      }
      MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> cancel()
    }
  }

  /** The photo goes back where it was, if it was following a finger. */
  fun cancel() {
    pending = null
    unwatch()
    if (tracker.cancel()) release(PhotoSwipeTracker.End(Kind.NONE, followed = true))
  }

  private fun flush() {
    val share = pending ?: return
    pending = null
    follow(share)
    unwatch()
    watching = true
    later(lost, LOST_MS)
  }

  private fun unwatch() {
    if (!watching) return
    watching = false
    forget(lost)
  }

  companion object { const val LOST_MS = 10_000L }
}
