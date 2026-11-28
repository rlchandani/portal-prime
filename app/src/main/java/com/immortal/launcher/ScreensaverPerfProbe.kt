/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Debug-only screensaver A/B probe. Measures the photo engine IN ITS NATURAL frame session — not via an adb-driven
 * preview, which this device's aloha presence/dream manager refuses to hold still. It samples frames + process memory
 * and logs one [TAG] line, read with `adb logcat -s SS_PERF`, so a web-vs-native comparison needs no fleet auth and no
 * held adb session.
 *
 * It samples in ROLLING [WINDOW_MS] windows for the whole session — one [TAG] line per window — so a multi-minute idle
 * dream yields many samples for a robust median (read passively with `adb logcat -s SS_PERF`; reading does not disturb
 * the idle). [stop] (host onPause) flushes the final partial window. Inert unless `BuildConfig.DEBUG`. One at a time.
 */
internal object ScreensaverPerfProbe {
  private const val TAG = "SS_PERF"
  private const val WINDOW_MS = 10_000L
  private const val MIN_FRAMES = 15

  private val active = AtomicBoolean(false)
  private var thread: HandlerThread? = null
  private var handler: Handler? = null
  private var window: Window? = null
  private var appContext: Context? = null
  private var engine: String = "?"
  private var winStartMs: Long = 0
  private var winStartCpu: Long = 0
  private var winIndex: Int = 0
  private var listener: Window.OnFrameMetricsAvailableListener? = null
  private val frames = AtomicLong(0)
  private val totalDurationNs = AtomicLong(0)
  private var ticker: Runnable? = null

  /** Begin rolling sampling on [window]; one log line every [WINDOW_MS] until [stop]. */
  fun measure(window: Window, context: Context, engine: String) {
    if (!BuildConfig.DEBUG) return
    if (!active.compareAndSet(false, true)) return
    frames.set(0); totalDurationNs.set(0)
    this.window = window
    this.appContext = context.applicationContext
    this.engine = engine
    this.winIndex = 0
    val t = HandlerThread("ss-perf").apply { start() }
    val h = Handler(t.looper)
    thread = t; handler = h
    val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
      frames.incrementAndGet()
      totalDurationNs.addAndGet(m.getMetric(FrameMetrics.TOTAL_DURATION))
    }
    listener = l
    winStartCpu = selfCpuJiffies()
    winStartMs = SystemClock.elapsedRealtime()
    if (!runCatching { window.addOnFrameMetricsAvailableListener(l, h); true }.getOrDefault(false)) {
      cleanup(); return
    }
    val tick = object : Runnable {
      override fun run() {
        if (!active.get()) return
        emit("window")
        handler?.postDelayed(this, WINDOW_MS)
      }
    }
    ticker = tick
    h.postDelayed(tick, WINDOW_MS)
  }

  /** Flush the final partial window when the frame leaves (host onPause). No-op if nothing is running. */
  fun stop() {
    if (!BuildConfig.DEBUG || !active.get()) return
    handler?.post { if (active.get()) { emit("exit"); detachAndCleanup() } }
  }

  /** Log one window's stats and reset the window counters for the next one. */
  private fun emit(reason: String) {
    val ctx = appContext ?: return
    val elapsedMs = (SystemClock.elapsedRealtime() - winStartMs).coerceAtLeast(1)
    val f = frames.getAndSet(0)
    val durNs = totalDurationNs.getAndSet(0)
    val endCpu = selfCpuJiffies()
    winIndex++
    if (f >= MIN_FRAMES) {
      val avgFrameMs = durNs.toDouble() / f / 1e6
      val fps = f * 1000.0 / elapsedMs
      val cpuPct = cpuPercent(winStartCpu, endCpu, elapsedMs)
      val mi = Debug.MemoryInfo().also { runCatching { Debug.getMemoryInfo(it) } }
      val selfPssMb = runCatching { mi.totalPss / 1024 }.getOrDefault(-1)
      fun stat(k: String) = runCatching { mi.getMemoryStat(k)?.toLong()?.div(1024) ?: -1 }.getOrDefault(-1L)
      val gfxMb = stat("summary.graphics")      // GPU textures/EGL — lever = decode resolution (quality tradeoff)
      val javaMb = stat("summary.java-heap")
      val nativeMb = stat("summary.native-heap") // decoded Bitmaps live here on modern Android
      val proc = processMemory(ctx)
      Log.i(TAG, "engine=$engine win=$winIndex sampledMs=$elapsedMs via=$reason frames=$f fps=${fmt(fps)} " +
          "avgFrameMs=${fmt(avgFrameMs)} selfCpu=${fmt(cpuPct)}% selfPss=${selfPssMb}MB " +
          "gfx=${gfxMb}MB nativeHeap=${nativeMb}MB javaHeap=${javaMb}MB " +
          "totalPss=${proc.totalPssMb}MB webviewProc=${proc.webview}")
    } else {
      Log.i(TAG, "engine=$engine win=$winIndex sampledMs=$elapsedMs via=$reason frames=$f (idle/too few)")
    }
    winStartMs = SystemClock.elapsedRealtime()
    winStartCpu = endCpu
  }

  private fun detachAndCleanup() {
    val w = window; val l = listener
    runCatching { if (w != null && l != null) w.removeOnFrameMetricsAvailableListener(l) }
    cleanup()
  }

  private fun cleanup() {
    ticker?.let { handler?.removeCallbacks(it) }
    ticker = null
    thread?.quitSafely()
    thread = null; handler = null; window = null; appContext = null; listener = null
    active.set(false)
  }

  private data class ProcMem(val totalPssMb: Int, val webview: String)

  private fun processMemory(context: Context): ProcMem = runCatching {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mine = am.runningAppProcesses.orEmpty().filter { it.processName.startsWith(context.packageName) }
    val pids = mine.map { it.pid }.toIntArray()
    if (pids.isEmpty()) return@runCatching ProcMem(-1, "unknown")
    val infos = am.getProcessMemoryInfo(pids)
    val totalPssMb = infos.sumOf { it.totalPss } / 1024
    val wv = mine.filter { it.processName != context.packageName }
    val webview = if (wv.isEmpty()) "none (in-process)"
    else wv.joinToString(",") { p ->
      val pss = infos.getOrNull(mine.indexOf(p))?.totalPss?.div(1024) ?: -1
      "${p.processName.substringAfterLast(':')}:${pss}MB"
    }
    ProcMem(totalPssMb, webview)
  }.getOrDefault(ProcMem(-1, "unavailable"))

  private fun selfCpuJiffies(): Long = runCatching {
    val fields = File("/proc/self/stat").readText().trim().split(" ")
    val close = fields.indexOfLast { it.endsWith(")") }
    val base = if (close >= 0) close else 1
    fields[base + 12].toLong() + fields[base + 13].toLong()
  }.getOrDefault(-1L)

  private fun cpuPercent(startJiffies: Long, endJiffies: Long, elapsedMs: Long): Double {
    if (startJiffies < 0 || endJiffies < 0) return -1.0
    val ticks = (endJiffies - startJiffies).coerceAtLeast(0)
    return ticks * 10.0 / elapsedMs * 100.0 // 100 Hz USER_HZ
  }

  private fun fmt(v: Double): String = if (v < 0) "n/a" else String.format("%.1f", v)
}
