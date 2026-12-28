/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How a room picture ended. [code] is all a log line may say. */
internal sealed interface RoomLookEnd {
  val code: String

  /** "Not now", or Back before the picture. */
  data object NotNow : RoomLookEnd { override val code = "not_now" }
  /** The picture was looked at and is gone. */
  data object Closed : RoomLookEnd { override val code = "closed" }
  data object CoveredOrDark : RoomLookEnd { override val code = "covered_or_dark" }
  /** The camera didn't open, was taken by a call or a glance, or gave no usable frame. */
  data object NoPicture : RoomLookEnd { override val code = "no_picture" }
  /** Home Assistant said yes. [at] is the clock time to show. */
  data class Sent(val at: String) : RoomLookEnd { override val code = "sent" }
  /** The sender knows that no try can have reached Home Assistant. */
  data object NotSent : RoomLookEnd { override val code = "not_sent" }
  /** Every other end once the post began, whoever or whatever ended it: nobody can promise that nothing arrived. */
  data object MaybeSent : RoomLookEnd { override val code = "maybe_sent" }
  data class Refused(val why: RoomLookRefusal) : RoomLookEnd { override val code get() = why.code }

  /** Nothing left to say, or no longer our screen to say it on. */
  val leavesAtOnce: Boolean
    get() = this == NotNow || this == Closed ||
        this is Refused && (why == RoomLookRefusal.NOT_IN_FRONT || why == RoomLookRefusal.SCREEN_NOT_AWAKE)
}

internal sealed interface RoomLookStep {
  data class Countdown(val seconds: Int) : RoomLookStep
  /** The only step with the camera open. */
  data object Taking : RoomLookStep
  /** A frame was chosen; the camera closes while it is made into a picture. */
  data object Keeping : RoomLookStep
  data object Picture : RoomLookStep
  /** On its way to Home Assistant, instead of [Picture]. */
  data object Sending : RoomLookStep
  data class Ended(val end: RoomLookEnd) : RoomLookStep
}

/**
 * One room picture on the screen, from its countdown to its end. Pure: [RoomLookActivity] feeds it the clock, the
 * checks, the camera's frames and every reason to stop.
 *
 * | Step      | Event                                          | Next      |
 * |-----------|------------------------------------------------|-----------|
 * | Countdown | [COUNTDOWN_MS] over, and checked at least once | Taking    |
 * | Countdown | [COUNTDOWN_MS] over, never checked             | Ended     |
 * | Taking    | a settled, bright frame after [PREVIEW_MS]     | Keeping   |
 * | Taking    | [GOOD_FRAME_MS] without one, camera lost       | Ended     |
 * | Keeping   | the picture is made                            | Picture   |
 * | Picture   | [SHOW_MS]                                      | Ended     |
 * | Keeping   | the picture is made and is for Home Assistant  | Sending   |
 * | Sending   | an answer, or [SEND_MS] without one            | Ended     |
 * | any       | [stop], a refusing or missing check            | Ended     |
 *
 * Out of Sending there are three ends only: Sent, NotSent when the sender is certain, and MaybeSent.
 *
 * Ended is final, and [onEnd] runs exactly once, on whichever thread ended it. Safe from any thread. Times are
 * `elapsedRealtime`.
 */
internal class RoomLookSession(startedMs: Long, private val onEnd: () -> Unit) {
  private val steps = MutableStateFlow<RoomLookStep>(RoomLookStep.Countdown((COUNTDOWN_MS / SECOND_MS).toInt()))
  val step: StateFlow<RoomLookStep> = steps.asStateFlow()
  val running: Boolean get() = steps.value !is RoomLookStep.Ended

  private var stepMs = startedMs
  /** Null until the first check, which has the whole countdown to answer. */
  private var checkedMs: Long? = null
  private var firstFrameMs: Long? = null
  private var frames = 0
  private var dark = false

  /** Time passes. */
  @Synchronized
  fun tick(nowMs: Long) {
    val now = steps.value
    if (now is RoomLookStep.Ended) return
    // No answer is not a yes: a check that hangs must not leave the camera open.
    val seen = checkedMs
    if (seen != null && nowMs - seen > STALE_MS) return end(RoomLookEnd.Refused(RoomLookRefusal.UNREADABLE))
    val spent = nowMs - stepMs
    when (now) {
      is RoomLookStep.Countdown -> count(spent, nowMs)
      RoomLookStep.Taking -> if (spent >= GOOD_FRAME_MS) end(if (dark) RoomLookEnd.CoveredOrDark else RoomLookEnd.NoPicture)
      RoomLookStep.Keeping -> if (spent >= KEEP_MS) end(RoomLookEnd.NoPicture)
      RoomLookStep.Picture -> if (spent >= SHOW_MS) end(RoomLookEnd.Closed)
      RoomLookStep.Sending -> if (spent >= SEND_MS) end(RoomLookEnd.MaybeSent)
      is RoomLookStep.Ended -> Unit
    }
  }

  private fun count(spent: Long, nowMs: Long) {
    if (spent >= COUNTDOWN_MS) {
      return if (checkedMs != null) go(RoomLookStep.Taking, nowMs) else end(RoomLookEnd.Refused(RoomLookRefusal.UNREADABLE))
    }
    val left = (COUNTDOWN_MS - spent + SECOND_MS - 1) / SECOND_MS
    steps.value = RoomLookStep.Countdown(left.coerceAtLeast(1).toInt())
  }

  /** The Portal was looked at again; [why] is what speaks against the picture now. */
  @Synchronized
  fun checked(nowMs: Long, why: RoomLookRefusal?) {
    // The camera is closing or closed, so the wake word opens the microphone. That is no reason to lose the picture.
    val step = steps.value
    val cameraDone = step == RoomLookStep.Keeping || step == RoomLookStep.Picture || step == RoomLookStep.Sending
    val wakeWordBack = why == RoomLookRefusal.JARVIS && cameraDone
    if (why != null && !wakeWordBack) return end(RoomLookEnd.Refused(why))
    checkedMs = nowMs
  }

  /** A camera frame of brightness [luma]. True once: for the frame to keep. */
  @Synchronized
  fun frame(nowMs: Long, luma: Float): Boolean {
    if (steps.value != RoomLookStep.Taking) return false
    val first = firstFrameMs ?: nowMs.also { firstFrameMs = it }
    frames++
    dark = luma < GlanceResult.DARK_LUMA
    if (dark || frames <= WhosThereGlance.SETTLE_FRAMES || nowMs - first < PREVIEW_MS) return false
    go(RoomLookStep.Keeping, nowMs)
    return true
  }

  /** The chosen frame was made into a picture, or not ([made]). False when it isn't wanted any more: wipe it. */
  @Synchronized
  fun taken(made: Boolean, nowMs: Long): Boolean {
    if (steps.value != RoomLookStep.Keeping) return false
    if (made) go(RoomLookStep.Picture, nowMs) else end(RoomLookEnd.NoPicture)
    return made
  }

  /** The picture was made and goes out now. False when it isn't wanted any more: wipe it. */
  @Synchronized
  fun sending(nowMs: Long): Boolean {
    if (steps.value != RoomLookStep.Keeping) return false
    go(RoomLookStep.Sending, nowMs)
    return true
  }

  /** How the post ended, [at] a clock time to show. */
  @Synchronized
  fun sent(delivery: RoomLookDelivery, at: String) {
    if (steps.value != RoomLookStep.Sending) return
    end(when {
      delivery.result == RoomLookSent.SENT -> RoomLookEnd.Sent(at)
      delivery.mayHaveArrived -> RoomLookEnd.MaybeSent
      else -> RoomLookEnd.NotSent
    })
  }

  /** The camera is gone. After the frame was chosen that no longer matters. */
  @Synchronized
  fun cameraFailed() {
    if (steps.value == RoomLookStep.Taking) end(RoomLookEnd.NoPicture)
  }

  @Synchronized
  fun stop(why: RoomLookEnd) = end(why)

  private fun go(next: RoomLookStep, nowMs: Long) {
    stepMs = nowMs
    steps.value = next
  }

  private fun end(why: RoomLookEnd) {
    if (!running) return
    val unsure = steps.value == RoomLookStep.Sending && why !is RoomLookEnd.Sent && why != RoomLookEnd.NotSent
    steps.value = RoomLookStep.Ended(if (unsure) RoomLookEnd.MaybeSent else why)
    onEnd()
  }

  companion object {
    private const val SECOND_MS = 1_000L
    const val COUNTDOWN_MS = 5_000L
    /** The live preview is seen at least this long before the picture. */
    const val PREVIEW_MS = 1_000L
    /** No good frame for this long closes the camera, well before Meta's 7 s ([CAMERA_LIMIT_MS]). */
    const val GOOD_FRAME_MS = 4_000L
    const val KEEP_MS = 2_000L
    const val CAMERA_LIMIT_MS = 7_000L
    /** The room doesn't stay on the screen when nobody closes the picture. */
    const val SHOW_MS = 60_000L
    /** Longer than a post with its retry, also behind a card that is on its way: [RoomLookSender] has the real limits. */
    const val SEND_MS = 65_000L
    const val STALE_MS = 2_000L
    /** How long the last line stays up. */
    const val RESULT_MS = 10_000L
  }
}
