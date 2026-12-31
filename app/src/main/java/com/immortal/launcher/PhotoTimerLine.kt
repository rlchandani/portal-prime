/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.text.BreakIterator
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
    /** What somebody called it; null when nobody did, or when it isn't to be shown. */
    val name: String? = null,
    /** How many other timers run or are paused; 0 when that isn't to be shown. */
    val more: Int = 0,
) {
  /** "8:12", or "8:12 · 1 more". */
  val rest: String get() = if (more == 0) time else "$time · $more more"

  companion object {
    private const val HOUR_S = 3_600L

    /**
     * The old single timer ([TimerStore]) first, else the household timer that ends next. Null while nothing counts
     * down, and while the old timer rings, which has its own screen. With [names] ([PhotoTimerNames]) it also says
     * which timer it is, but not to [guests], and how many others there are.
     */
    fun of(
        timer: TimerStore.State, shared: List<SharedTimer>, nowMs: Long, names: Boolean = false, guests: Boolean = false,
    ): PhotoTimerLine? {
      if (timer.ringing) return null
      val own = timer.remaining(nowMs)
      if (own > 0L) return line(own, counting = timer.running, more = if (names) others(shared, nowMs) else 0)
      // One that is due this moment waits for its alarm; it must not hide the next.
      val counting = { it: SharedTimer -> it.state == SharedTimerState.RUNNING && it.remaining(nowMs) > 0L }
      if (shared.none(counting)) return null
      val next = SharedTimerMerge.display(shared, nowMs).first(counting)
      return line(next.remaining(nowMs), counting = true,
          name = next.name.trim().takeIf { names && !guests && it.isNotEmpty() && it != SharedTimer.DEFAULT_NAME },
          more = if (names) others(shared, nowMs) - 1 else 0)
    }

    /** Running or paused. One that rings has its own card. */
    private fun others(shared: List<SharedTimer>, nowMs: Long): Int = shared.count { it.remaining(nowMs) > 0L }

    private fun line(leftMs: Long, counting: Boolean, name: String? = null, more: Int = 0) =
        PhotoTimerLine(clock(leftMs), if (counting) leftMs % 1_000L + 1L else null, name, more)

    fun clock(leftMs: Long): String {
      val seconds = leftMs / 1_000L
      return if (seconds >= HOUR_S) "%d:%02d:%02d".format(seconds / HOUR_S, seconds / 60 % 60, seconds % 60)
      else "%d:%02d".format(seconds / 60, seconds % 60)
    }
  }
}

/**
 * Names over the photos, where visitors can read them: off until somebody switches it on, per Portal. Saved beside the
 * old timer ([TimerStore]), which is read at the same moments and has been opened off the main thread by then.
 */
internal object PhotoTimerNames {
  private const val PREFS = "immortal_timer"
  private const val KEY_ENABLED = "names_over_photos"

  fun load(context: Context): Boolean = processPrefs(context, PREFS).getBoolean(KEY_ENABLED, false)

  fun setEnabled(context: Context, on: Boolean) = processPrefs(context, PREFS).edit().putBoolean(KEY_ENABLED, on).apply()
}

/** One place's "Pasta 8:12 · 1 more" in the width it has: a long name is cut, the time never. */
internal class PhotoTimerFit {
  private data class Asked(val name: String, val shape: String, val widthPx: Float, val textPx: Float)

  private var asked: Asked? = null
  private var cut = ""

  /**
   * [unnamed] is written before the time where there is no name. [measure] is asked again only when a digit comes or
   * goes, not each second.
   */
  fun text(line: PhotoTimerLine, unnamed: String, widthPx: Float, textPx: Float, measure: (String) -> Float): String {
    val name = line.name ?: return unnamed + line.rest
    val now = Asked(name, line.rest.replace(DIGIT, "0"), widthPx, textPx)
    if (now != asked) {
      asked = now
      cut = cut(name, widthPx - measure(" ${now.shape}"), measure)
    }
    return if (cut.isEmpty()) line.rest else "$cut ${line.rest}"
  }

  private fun cut(name: String, roomPx: Float, measure: (String) -> Float): String {
    if (measure(name) <= roomPx) return name
    val characters = BreakIterator.getCharacterInstance().also { it.setText(name) }
    var end = characters.preceding(name.length)
    while (end > 0) {
      val shorter = name.substring(0, end).trimEnd() + "…"
      if (measure(shorter) <= roomPx) return shorter
      end = characters.previous()
    }
    return ""
  }

  private companion object { val DIGIT = Regex("[0-9]") }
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
    /** [PhotoTimerNames] as it is saved; read with the old timer. */
    private val storedNames: () -> Boolean = { false },
    private val guests: (nowMs: Long) -> Boolean = { GuestMode.isOn(it) },
) {
  private var stopListening: (() -> Unit)? = null
  private var timer = TimerStore.State()
  private var names = false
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
      names = storedNames()
    }
    val line = PhotoTimerLine.of(timer, shared(), now, names, guests = names && guests(now))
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
