/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.SystemClock
import java.util.UUID

/**
 * What one second of the photo frame's clock face costs the main thread: CPU time and allocated bytes per tick of the
 * real, detached renderer, once a second for "seconds" (600). It uses only names that the renderer had before its tick
 * was split, so the same file measures the commit before. No window, network or household data.
 */
internal object FaceTickCostDeviceChecks {
  private const val TICK_MS = 1_000L

  @Suppress("DEPRECATION") // Per-thread allocation counts have no other source.
  fun run(probe: Instrumentation, options: Bundle): Bundle {
    val ticks = options.getString("seconds")?.toIntOrNull()?.coerceIn(10, 3_600) ?: 600
    val prefsName = "face-tick-cost-owned-${UUID.randomUUID()}"
    val prefs = probe.targetContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    val scoped = object : ContextWrapper(probe.targetContext) {
      override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
      override fun getApplicationContext(): Context = this
    }
    prefs.edit().putBoolean("show_now_playing", false).commit()
    val nanos = LongArray(ticks)
    val bytes = LongArray(ticks)
    var renderer: FaceRenderer? = null
    try {
      probe.runOnMainSync {
        val face = FaceCatalog.entryFor("minimal").build(scoped)
            .copy(weather = WeatherSpec(enabled = true), battery = BatterySpec(enabled = true))
        renderer = FaceRenderer(scoped, weatherFetch = { "Generated 21" }).also { it.start(face) }
      }
      val host = checkNotNull(renderer)
      val tick = field(host, "tick") as Runnable
      val ui = field(host, "ui") as Handler
      probe.runOnMainSync { ui.removeCallbacks(tick) }
      Debug.startAllocCounting()
      for (i in 0 until ticks) {
        SystemClock.sleep(TICK_MS)
        probe.runOnMainSync {
          val bytesBefore = Debug.getThreadAllocSize()
          val began = Debug.threadCpuTimeNanos()
          tick.run()
          nanos[i] = Debug.threadCpuTimeNanos() - began
          bytes[i] = (Debug.getThreadAllocSize() - bytesBefore).toLong()
          ui.removeCallbacks(tick)
        }
      }
    } finally {
      Debug.stopAllocCounting()
      probe.runOnMainSync { renderer?.stop() }
      probe.targetContext.deleteSharedPreferences(prefsName)
    }
    // Without a reading (-1 clock, 0 bytes) the numbers prove nothing.
    val measured = nanos.all { it > 0 } && bytes.any { it > 0 }
    return Bundle().apply {
      putBoolean("faceTickCostPassed", measured)
      putInt("faceTickCostTicks", ticks)
      putLong("faceTickCostMeanMicros", nanos.average().toLong() / 1_000)
      putLong("faceTickCostMedianMicros", nanos.sorted()[ticks / 2] / 1_000)
      putLong("faceTickCostP95Micros", nanos.sorted()[ticks * 95 / 100] / 1_000)
      putLong("faceTickCostMeanBytes", bytes.average().toLong())
      putLong("faceTickCostMedianBytes", bytes.sorted()[ticks / 2])
    }
  }

  private fun field(renderer: FaceRenderer, name: String): Any? =
      FaceRenderer::class.java.getDeclaredField(name).apply { isAccessible = true }.get(renderer)
}
