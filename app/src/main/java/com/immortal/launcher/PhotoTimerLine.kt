/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** The countdown over the photos, the same for the clock face ([FaceRenderer]) and split screen ([SplitGlancePanel]). */
internal data class PhotoTimerLine(
    /** "8:12", from one hour on "1:30:00". */
    val time: String,
    /** When [time] is next out of date; null while it stands still. */
    val changesInMs: Long?,
) {
  companion object {
    private const val HOUR_S = 3_600L

    /**
     * The old single timer ([TimerStore]) first, else the household timer that ends next. Null while nothing counts
     * down, and while the old timer rings, which has its own screen.
     */
    fun of(timer: TimerStore.State, shared: List<SharedTimer>, nowMs: Long): PhotoTimerLine? {
      if (timer.ringing) return null
      val own = timer.remaining(nowMs)
      if (own > 0L) return line(own, counting = timer.running)
      // One that is due this moment waits for its alarm; it must not hide the next.
      val counting = { it: SharedTimer -> it.state == SharedTimerState.RUNNING && it.remaining(nowMs) > 0L }
      if (shared.none(counting)) return null
      return line(SharedTimerMerge.display(shared, nowMs).first(counting).remaining(nowMs), counting = true)
    }

    private fun line(leftMs: Long, counting: Boolean) =
        PhotoTimerLine(clock(leftMs), if (counting) leftMs % 1_000L + 1L else null)

    fun clock(leftMs: Long): String {
      val seconds = leftMs / 1_000L
      return if (seconds >= HOUR_S) "%d:%02d:%02d".format(seconds / HOUR_S, seconds / 60 % 60, seconds % 60)
      else "%d:%02d".format(seconds / 60, seconds % 60)
    }
  }
}

/**
 * Keeps a [PhotoTimerLine] up to date where nothing else ticks each second. It wakes each second only while a timer
 * counts down and the place is in use ([setActive]); otherwise it waits to be told of a change. Main thread, except
 * for what [listen] reports.
 */
internal class PhotoTimerWatch(
    /** The owner's main-thread queue; safe from any thread. */
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    /** The old single timer as it is saved. */
    private val stored: () -> TimerStore.State,
    private val show: (PhotoTimerLine?) -> Unit,
    private val shared: () -> List<SharedTimer> = { SharedTimers.timers.value },
    /** Starts to report changes, from any thread; returns what ends it. */
    private val listen: (changed: () -> Unit) -> (() -> Unit) = { changes(changed = it) },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
  private var stopListening: (() -> Unit)? = null
  private var timer = TimerStore.State()
  private var readMinute = Long.MIN_VALUE
  @Volatile private var stale = true
  private val wake = Runnable { look() }

  fun setActive(active: Boolean) {
    if (active == (stopListening != null)) return
    if (active) {
      stale = true
      // What it reports while it starts is dropped by the look below, so nothing wakes for it.
      stopListening = listen {
        stale = true
        remove(wake)
        post(wake, 0L)
      }
      look()
    } else {
      stopListening?.invoke()
      stopListening = null
      remove(wake)
    }
  }

  private fun look() {
    if (stopListening == null) return
    remove(wake)
    val now = nowMs()
    val minute = Math.floorDiv(now, 60_000L)
    if (stale || minute != readMinute) {
      stale = false // First: a change during the read is read again.
      readMinute = minute
      timer = stored()
    }
    val line = PhotoTimerLine.of(timer, shared(), now)
    show(line)
    line?.changesInMs?.let { post(wake, it) }
  }

  companion object {
    /**
     * Every change of the old timer and of the household's, from this Portal or another. The household's list also
     * reports once while this starts.
     */
    fun changes(context: CoroutineContext = Dispatchers.Main.immediate, changed: () -> Unit): () -> Unit {
      TimerStore.addListener(changed)
      val job = CoroutineScope(context).launch { SharedTimers.timers.collect { changed() } }
      return {
        TimerStore.removeListener(changed)
        job.cancel()
      }
    }
  }
}
