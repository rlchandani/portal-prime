/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/**
 * When a weather line of the photo frame (the clock face, the dashboard, the split screen) asks, and what it shows
 * meanwhile. As on Home: after a failure again in 1, 2, 4, 8 and then 15 minutes ([HomeWeatherKeep.waitMs]) or as soon as
 * the network is back, and the last reading stays for up to 3 hours.
 *
 * [refresh] is the owner's one task on its main-thread queue ([post], [remove]; safe from any thread). It calls [ask]
 * while the line is in use. [read] answers on the main thread. All else is main thread only.
 */
internal class FrameWeather(
    private val refreshMs: Long,
    /** Elapsed time since boot: a clock that is set changes nothing. */
    private val nowMs: () -> Long,
    private val refresh: Runnable,
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val read: (answered: (Answer) -> Unit) -> Unit,
    private val show: (Reading?) -> Unit,
    /** False while nobody sees this line: then a failure waits like a success. */
    private val eager: () -> Boolean = { true },
) {
  /** [text] as "Smaller weather" writes it; [today] only with "Larger weather". */
  data class Reading(val text: String, val today: Weather.Today? = null) {
    companion object {
      fun of(text: String): Reading? = if (text.isBlank()) null else Reading(text)
      fun of(today: Weather.Today?): Reading? = today?.let { Reading(LargeWeather.now(it), it) }
    }
  }

  /** A null [reading] is a failure. [fahrenheit] is the unit it was read in, null when unknown. */
  data class Answer(val reading: Reading?, val atMs: Long, val fahrenheit: Boolean? = null)

  private var kept: HomeWeatherKeep<Reading>? = null
  private var keptFahrenheit: Boolean? = null
  private var failures = 0
  private var asking = false
  /** The newest read; the answer of an older one is dropped. */
  private var turn = 0
  /** [NetworkReturns.count] when the read began. */
  private var returns = 0
  private var stopListening: (() -> Unit)? = null
  private val networkBack = Runnable {
    // A read that is out sees the return itself, once it fails.
    if (stopListening == null || asking) return@Runnable
    failures = 0
    refresh.run()
  }

  /** Reads now, unless a read is out, and sets the time of the next one. */
  fun ask() {
    val held = kept
    if (held != null && held.shown(nowMs()) == null) {
      kept = null
      show(null)
    }
    remove(refresh)
    if (!asking) {
      asking = true
      returns = NetworkReturns.count.value
      val mine = ++turn
      read { answer -> if (mine == turn) answered(answer) }
    }
    if (asking) post(refresh, refreshMs)
  }

  private fun answered(answer: Answer) {
    asking = false
    val now = nowMs()
    // What was read in the other unit would now be wrong.
    val before = kept?.takeIf { answer.fahrenheit == keptFahrenheit }
    keptFahrenheit = answer.fahrenheit
    val held = HomeWeatherKeep.after(before, answer.reading, if (answer.reading != null) answer.atMs else now)
        ?.takeIf { it.shown(now) != null }
    kept = held
    show(held?.reading)
    remove(refresh)
    if (answer.reading != null || !eager()) {
      failures = 0
      quit()
      // The answer can have waited while the host was away.
      post(refresh, (refreshMs - (now - answer.atMs)).coerceIn(0L, refreshMs))
      return
    }
    if (stopListening == null) stopListening = NetworkReturns.listen {
      // Once, however often the network came and went while the host was away.
      remove(networkBack)
      post(networkBack, 0L)
    }
    if (NetworkReturns.count.value != returns) {
      failures = 0
      post(refresh, 0L)
    } else post(refresh, minOf(refreshMs, HomeWeatherKeep.waitMs(null, held, now, ++failures)))
  }

  /** Another place: nothing known so far is true there. The owner asks next. */
  fun forget() {
    turn++
    asking = false
    failures = 0
    kept = null
    show(null)
  }

  /** The line is hidden or gone: no listener stays and no answer counts. The owner drops its queue; [ask] starts again. */
  fun end() {
    turn++
    asking = false
    failures = 0
    quit()
  }

  private fun quit() {
    stopListening?.invoke()
    stopListening = null
  }

  companion object {
    /** Worker thread: what [read] gives, in one unit. When the unit was changed during the read it is read again. */
    fun answer(context: Context, nowMs: () -> Long, read: () -> Reading?): Answer {
      fun unit(): Boolean? = runCatching { ImmortalSettings.useFahrenheit(context) }.getOrNull()
      fun reading(): Reading? = runCatching(read).getOrNull()
      val asked = unit()
      val first = reading()
      val unit = unit()
      return Answer(if (unit == asked) first else reading(), nowMs(), unit)
    }
  }
}
