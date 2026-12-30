/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import com.immortal.launcher.ui.theme.PortalPrimeTheme
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Debug-only timing of the shipped household list ([HouseholdListColumns]) with made-up items: open it, tick one,
 * let its clock move one second, scroll to the end. The household's own list is neither read nor changed. Logs
 * durations and counts only, as medians over the rounds (one more round first, not counted):
 *
 *     adb -s <emulator> shell am start -S -n \
 *       com.immortal.launcher.debug/com.immortal.launcher.HouseholdListSpeedActivity
 *     adb -s <emulator> logcat -s HouseholdListSpeed
 *
 * It measures 20, 200 and 600 items in two columns; `--ei items 200` measures one size, `--ei columns 1` one column,
 * `--ez footer true` the turned small Portal's shared scroll, `--ei rounds 10` the rounds. Wait for "done". To compare
 * two versions, install and run them in turn (old, new, new, old): a debug build is slow, so only the ratio counts.
 */
class HouseholdListSpeedActivity : ComponentActivity() {
  private val frames = ArrayList<Long>()
  private val onFrame = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
    frames += metrics.getMetric(FrameMetrics.TOTAL_DURATION)
  }
  private var view by mutableStateOf<HouseholdListView?>(null)
  private var scroll by mutableStateOf(ScrollState(0))

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    window.addOnFrameMetricsAvailableListener(onFrame, Handler(Looper.getMainLooper()))
    val sizes = intent.getIntExtra("items", 0).takeIf { it > 0 }?.let { listOf(it.coerceAtMost(HouseholdListOps.MAX_ITEMS)) } ?: SIZES
    val columns = intent.getIntExtra("columns", 2).coerceIn(1, 2)
    val rounds = intent.getIntExtra("rounds", ROUNDS).coerceIn(1, MAX_ROUNDS)
    val footer = intent.getBooleanExtra("footer", false)
    val stepPx = SCROLL_STEP_DP * resources.displayMetrics.density
    val below: (@Composable () -> Unit)? = if (footer) { { Text("Footer", Modifier.height(200.dp)) } } else null
    setContent {
      PortalPrimeTheme(darkTheme = false) {
        val toast = remember { HouseholdListToast() }
        Box(Modifier.fillMaxSize().background(LocalApprovedPalette.current.background).padding(24.dp)) {
          view?.let {
            HouseholdListColumns(it, toast, singleColumn = columns == 1, onOpenItem = {}, onClearDone = {},
                modifier = Modifier.fillMaxSize(), footer = below, scroll = scroll)
          }
        }
        LaunchedEffect(Unit) {
          delay(START_MS)
          for (size in sizes) {
            round(size, stepPx)
            val all = List(rounds) { round(size, stepPx) }
            Log.i(TAG, "items=$size columns=$columns footer=$footer rounds=$rounds " +
                "openMs=${median(all.map { it.open })} tickMs=${median(all.map { it.tick })} secondMs=${median(all.map { it.second })} " +
                "scrollFrameMs=${median(all.map { it.scrollMedian })} scrollSlowestMs=${median(all.map { it.scrollMax })} " +
                "scrollFrames=${all.map { it.scrollFrames }.sorted()[all.size / 2]}")
          }
          Log.i(TAG, "done")
        }
      }
    }
  }

  override fun onDestroy() {
    window.removeOnFrameMetricsAvailableListener(onFrame)
    super.onDestroy()
  }

  /** Nanoseconds of frame work for each step. */
  private class Round(val open: Long, val tick: Long, val second: Long, val scrollMedian: Long, val scrollMax: Long, val scrollFrames: Int)

  private suspend fun round(size: Int, stepPx: Float): Round {
    val now = System.currentTimeMillis()
    val start = HouseholdListView(madeUp(size, now), HouseholdListSyncState(everExchanged = true), now, use24 = false)
    step { view = null }
    val open = step { scroll = ScrollState(0); view = start }
    val first = start.list.open().first()
    val ticked = HouseholdListOps.setDone(start.list, first.id, true, "Kitchen", now).state
    val tick = step { view = start.copy(list = ticked) }
    val second = step { view = start.copy(list = ticked, now = now + 1_000) }
    val moved = step { while (scroll.canScrollForward) { scroll.scrollBy(stepPx); withFrameNanos {} } }
    return Round(open.sum(), tick.sum(), second.sum(), moved.sorted().getOrElse(moved.size / 2) { 0L }, moved.maxOrNull() ?: 0L, moved.size)
  }

  /** The durations of the frames [action] causes. Two frames pass before the wait, so a frame longer than it still counts. */
  private suspend fun step(action: suspend () -> Unit): List<Long> {
    frames.clear()
    action()
    repeat(2) { withFrameNanos {} }
    delay(SETTLE_MS)
    return frames.toList()
  }

  /** Every fourth item is already ticked. */
  private fun madeUp(size: Int, now: Long): HouseholdListState = HouseholdListState((0 until size).map { i ->
    val stamp = Stamp(now - i * 60_000L, "Kitchen")
    HouseholdItem("h%015x".format(Locale.ROOT, i), TextReg("Thing number $i", stamp, 0L), Reg(i % 4 == 3, stamp), Reg(i.toDouble(), stamp), stamp)
  }.associateBy { it.id })

  private fun median(ns: List<Long>): String {
    val s = ns.sorted()
    val mid = if (s.size % 2 == 1) s[s.size / 2].toDouble() else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    return "%.1f".format(Locale.ROOT, mid / 1_000_000)
  }

  private companion object {
    const val TAG = "HouseholdListSpeed"
    val SIZES = listOf(20, 200, 600)
    const val ROUNDS = 10
    const val MAX_ROUNDS = 100
    const val START_MS = 2_000L
    const val SETTLE_MS = 300L
    const val SCROLL_STEP_DP = 100f
  }
}
