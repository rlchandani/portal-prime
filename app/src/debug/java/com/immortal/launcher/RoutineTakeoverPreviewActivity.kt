/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets

/**
 * Debug-only pictures of the shipped full-screen routine with made-up children. Silent: nothing is saved, started or
 * announced, and the clock stands still (12:45 unless `at` says otherwise). Cards and tabs do nothing; the close button
 * closes only these pictures, never a routine that is really running.
 *
 * Set the screen first (emulator only; `wm size reset` and `wm density reset` afterwards):
 * upright Mini `wm size 800x1280`, turned Mini `1280x800`, Portal+ `1920x1280` and `1280x1920`, always `wm density 160`.
 *
 *     adb -s <emulator> shell am start -S -n \
 *       com.immortal.launcher.debug/com.immortal.launcher.RoutineTakeoverPreviewActivity --ei kids 2 --ei cards 5
 *
 * More: `--ei kids 0..4`, `--ei cards 1..8`, `--ei done 2`, `--ef fontScale 1.3`,
 * `--ei at 1155` (minute of the day, here 7:15 PM), `--ei minutes 5..240` (with `ticking`: the routine's length), and `--ez <name> true` for
 * `use24`, `longNames`, `late`, `preview` (the "ticks are not saved" line), `chime` (the bubble), `cheer` (one
 * child is done) and `ticking` (the clock runs, as it does for a real routine: `scripts/measure_routine_page.sh`).
 */
class RoutineTakeoverPreviewActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
    val long = flag("longNames")
    val fontScale = intent.getFloatExtra("fontScale", 1f).coerceIn(0.5f, 2f)
    val kids = (if (long) LONG_KIDS else KIDS).take(intent.getIntExtra("kids", 2).coerceIn(0, 4))
    val labels = if (long) LONG_LABELS else PICTURES.map(RoutinePictures::defaultLabel)
    val cards = PICTURES.zip(labels).take(intent.getIntExtra("cards", 5).coerceIn(1, 8))
        .mapIndexed { i, (pic, label) -> RoutineCard("c$i", pic, label) }
    val at = intent.getIntExtra("at", NOON_45).coerceIn(60, 1380)
    val routine = Routine("preview", if (long) "Grandmother's afternoons" else "School morning", kids.map { it.id }, cards,
        List(7) { true }, at - 20, at + 20, enabled = true, skips = emptyList())
    val now = RoutineDates.localMs(DAY, at)
    val ticking = flag("ticking")
    // A running clock starts with the routine, so that a short one isn't over while it is measured.
    val minutes = if (ticking) intent.getIntExtra("minutes", 40).coerceIn(5, 240) else 40
    val left = if (flag("late")) -12 else if (ticking) minutes else 20
    val deadline = now + left * RoutineDates.MINUTE_MS
    val tab = RoutineRunLogic.kidKeys(routine).first()
    val ticks = mapOf(tab to cards.take(intent.getIntExtra("done", 0).coerceIn(0, 8)).map { it.id })
    val screen = RoutineScreen(routine, RoutineRun(routine.id, DAY, deadline - minutes * RoutineDates.MINUTE_MS, deadline, ticks = ticks),
        preview = flag("preview"), kidTab = tab, kidCheer = kids.firstOrNull()?.id.takeIf { flag("cheer") },
        chime = "Time for ${routine.name}".takeIf { flag("chime") })
    val clock = RunningClock(now)
    setContent {
      CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
        ProvideHearthpaneTouchTargets {
          val shown = if (ticking) rememberRoutineNow(screen.run, clock) else now
          RoutineTakeover(screen, kids, shown, flag("use24"), onHoldClose = ::finish, onEndPreview = ::finish, onTick = { _, _ -> })
        }
      }
    }
  }

  private fun flag(name: String) = intent.getBooleanExtra(name, false)

  /** Runs on from [startLocalMs], whatever the emulator's own clock says. */
  private class RunningClock(private val startLocalMs: Long) : RoutineClock {
    private val from = SystemClock.elapsedRealtime()
    override fun nowLocalMs(): Long = startLocalMs + SystemClock.elapsedRealtime() - from
    override fun toUtcMs(localMs: Long): Long = localMs
  }

  private companion object {
    const val DAY = 20766
    const val NOON_45 = 12 * 60 + 45
    val PICTURES = listOf("shirt", "bowl", "toothbrush", "shoes", "backpack", "coat", "bottle", "wash")
    val LONG_LABELS = listOf("Toothbrushing!", "Put on my coat", "Pack lunch bag", "Water bottle", "Backpack ready",
        "Handwashing it", "Tidy bedroom", "Brush teeth")
    val KIDS = listOf("Maya", "Leo", "Nora", "Sam").mapIndexed { i, n -> RoutineKid("k$i", n, if (i % 2 == 0) "fox" else "owl") }
    val LONG_KIDS = listOf("Maximiliana Rose", "Bartholomew Finn", "Wilhelmina Grace", "Christopher Jay")
        .mapIndexed { i, n -> RoutineKid("k$i", n, if (i % 2 == 0) "fox" else "owl") }
  }
}
