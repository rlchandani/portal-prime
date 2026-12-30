/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import android.view.MotionEvent

/**
 * Renews the overnight session when a finger lands on Home and when the last one leaves, not on the moves between:
 * outside a night session each renewal reads every photo frame setting, and a swipe sends about 60 moves a second.
 * In between, one event every [HOLD_NS] does, so an unbroken long gesture at night doesn't go dark under the finger; the
 * end counts too, so the session runs on from there. Main thread only.
 *
 * After `adb shell setprop log.tag.HomeTouch DEBUG`, one line per gesture: how many events it had, how many renewed the
 * session and what those took. Before this rule every event did, so the old cost is about `spent_us / renewed * events`.
 */
internal class HomeTouchRenewal(
    private val measuring: () -> Boolean = { Log.isLoggable(TAG, Log.DEBUG) },
    private val nowNs: () -> Long = System::nanoTime,
    private val report: (String) -> Unit = { Log.d(TAG, it) },
    private val renew: () -> Unit,
) {
  private var renewedAtNs = 0L
  private var measured = false
  private var events = 0
  private var renewed = 0
  private var spentNs = 0L

  /** [action] is the event's `actionMasked`. */
  fun onTouch(action: Int) {
    if (action == MotionEvent.ACTION_DOWN) begin()
    events++
    val now = nowNs()
    if (counts(action) || now - renewedAtNs >= HOLD_NS) {
      renewedAtNs = now
      if (measured) timed() else renew()
    }
    if (measured && action in ENDS) {
      report("gesture events=$events renewed=$renewed spent_us=${spentNs / NS_PER_US}")
      measured = false
    }
  }

  private fun begin() {
    measured = measuring()
    events = 0
    renewed = 0
    spentNs = 0L
  }

  private fun timed() {
    val from = nowNs()
    renew()
    spentNs += nowNs() - from
    renewed++
  }

  companion object {
    private const val TAG = "HomeTouch"
    private const val NS_PER_US = 1_000L
    /** Well under the shortest night session (a minute). */
    const val HOLD_NS = 10_000_000_000L
    private val ENDS = setOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)

    /** Always renews: the first finger down, the last one up, or the gesture taken away. */
    fun counts(action: Int): Boolean = action == MotionEvent.ACTION_DOWN || action in ENDS
  }
}
