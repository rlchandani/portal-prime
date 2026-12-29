/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import android.os.Trace
import android.util.Log
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.mockito.Mockito

/** Runs real composables without Android and without anything to draw, on the test's own thread. */
internal class HomeComposition {
  private object NoNodes : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index: Int, instance: Unit) = Unit
    override fun insertBottomUp(index: Int, instance: Unit) = Unit
    override fun remove(index: Int, count: Int) = Unit
    override fun move(from: Int, to: Int, count: Int) = Unit
    override fun onClear() = Unit
  }

  /** Android's clock since boot. */
  var elapsed = 0L

  /** Composes [content]; [test] gets "let everything settle". */
  fun run(content: @Composable () -> Unit, test: suspend (suspend () -> Unit) -> Unit) {
    Mockito.mockStatic(SystemClock::class.java).use { clock ->
      clock.`when`<Long> { SystemClock.elapsedRealtime() }.thenAnswer { elapsed }
      Mockito.mockStatic(Trace::class.java).use { Mockito.mockStatic(Log::class.java).use {
        runBlocking {
          val frames = BroadcastFrameClock()
          withContext(frames) {
            val recomposer = Recomposer(coroutineContext)
            val runner = launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
            val composition = Composition(NoNodes, recomposer)
            try {
              composition.setContent(content)
              test {
                repeat(20) {
                  Snapshot.sendApplyNotifications()
                  yield()
                  frames.sendFrame(0L)
                  yield()
                }
              }
            } finally {
              composition.dispose()
              recomposer.cancel()
              runner.cancel()
            }
          }
        }
      } }
    }
  }
}
