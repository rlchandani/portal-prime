/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.TimeUnit

/**
 * Debug-only measurement of [HttpCache] with five made-up downloads of 300 KB; no network, no real addresses. It uses only
 * the public functions, so the same screen measures any way of keeping them. One line per start, tag HttpCacheBench:
 *
 * - `kept_kb`: memory still in use after reading all five once and dropping the results. Counts only when `found=5`,
 *   so leave out the first start, which has nothing saved yet.
 * - `leave_wait_us`: how long the main thread was held between the end of onStop and its next message, where Android waits
 *   for unfinished preference writes. The save is made just before leaving, or inside onStop with `--ez atStop true`
 *   (the worst case).
 * - `save_us`: the middle one of five saves, on the thread that saves.
 *
 *     adb -s <emulator> shell am force-stop com.immortal.launcher.debug
 *     adb -s <emulator> shell am start -n com.immortal.launcher.debug/com.immortal.launcher.HttpCacheBenchActivity
 *     (wait 15 s) adb -s <emulator> logcat -d -s HttpCacheBench
 *
 * `--ez wide true` puts a curly quote in each text, as real headlines have: Android then keeps two bytes per letter. The
 * debug app must not be the default Home, or Home's own cards read the cache first.
 */
class HttpCacheBenchActivity : Activity() {
  private val main = Handler(Looper.getMainLooper())
  private var atStop = false
  private var body = ""
  private var report: String? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    atStop = intent.getBooleanExtra("atStop", false)
    val mark = if (intent.getBooleanExtra("wide", false)) "\u2019" else "'"
    Thread({ measure(mark) }, "http-cache-bench").start()
  }

  private fun measure(mark: String) {
    Thread.sleep(CALM_MS)
    val before = usedKb()
    val found = KEYS.count { HttpCache.get(applicationContext, it) != null }
    val kept = usedKb() - before
    val text = mark + LINE.repeat(BODY_CHARS / LINE.length)
    val saves = KEYS.map { key -> timedUs { HttpCache.put(applicationContext, key, text) } }.sorted()
    Thread.sleep(SETTLE_MS)
    val line = "found=$found kept_kb=$kept save_us=${saves[saves.size / 2]}"
    if (!atStop) HttpCache.put(applicationContext, KEYS.first(), text)
    main.post {
      body = text
      report = line
      moveTaskToBack(true)
    }
  }

  override fun onStop() {
    super.onStop()
    val line = report ?: return
    report = null
    if (atStop) Thread { HttpCache.put(applicationContext, KEYS.first(), body) }.apply { start(); join() }
    val leftNs = System.nanoTime()
    main.postAtFrontOfQueue {
      val waitUs = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - leftNs)
      Log.i(TAG, "$line leave_wait_us=$waitUs at_stop=$atStop")
      finish()
    }
  }

  private fun timedUs(work: () -> Unit): Long {
    val from = System.nanoTime()
    work()
    return TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - from)
  }

  private fun usedKb(): Long {
    val runtime = Runtime.getRuntime()
    repeat(3) {
      runtime.gc()
      Thread.sleep(GC_MS)
    }
    return (runtime.totalMemory() - runtime.freeMemory()) / 1024L
  }

  private companion object {
    const val TAG = "HttpCacheBench"
    const val BODY_CHARS = 300 * 1024
    const val LINE = "<item><title>Made-up headline for a measurement</title></item>\n"
    /** Past this app's own start-up work. */
    const val CALM_MS = 6_000L
    const val SETTLE_MS = 1_500L
    const val GC_MS = 150L
    val KEYS = (1..5).map { "bench:$it" }
  }
}
