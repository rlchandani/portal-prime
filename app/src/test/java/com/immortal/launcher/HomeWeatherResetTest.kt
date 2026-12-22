/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito

/** Home's weather requests answer separately; none may keep the old city's answer after the location changes. */
class HomeWeatherResetTest {
  private object NoNodes : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index: Int, instance: Unit) = Unit
    override fun insertBottomUp(index: Int, instance: Unit) = Unit
    override fun remove(index: Int, count: Int) = Unit
    override fun move(from: Int, to: Int, count: Int) = Unit
    override fun onClear() = Unit
  }

  /** What Compose's runtime and the refresh clock touch of Android; the test runs on this one thread. */
  private fun withAndroid(test: () -> Unit) = Mockito.mockStatic(SystemClock::class.java).use {
    Mockito.mockStatic(Trace::class.java).use { Mockito.mockStatic(Log::class.java).use { test() } }
  }

  @Test fun aNewLocationShowsNothingUntilItsOwnWeatherArrives() = withAndroid {
    runBlocking {
      val frames = BroadcastFrameClock()
      withContext(frames) {
        val recomposer = Recomposer(coroutineContext)
        val runner = launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(NoNodes, recomposer)
        var city = "Edmonds"
        var answer = CompletableDeferred(Unit)
        var shown: String? = "nothing composed"
        suspend fun settle() = repeat(20) {
          Snapshot.sendApplyNotifications()
          yield()
          frames.sendFrame(0L)
          yield()
        }
        try {
          composition.setContent {
            val weather by produceHomeWeather<String>("unit") {
              val asked = city
              answer.await()
              value = asked
            }
            shown = weather
          }
          settle()
          assertEquals("Edmonds", shown)

          city = "Boston"
          answer = CompletableDeferred()
          val prefs = ScreensaverTestPrefs()
          Mockito.`when`(prefs.context.getSharedPreferences("immortal_weather", Context.MODE_PRIVATE)).thenReturn(prefs)
          Weather.onPlaceChanged(prefs.context)
          settle()
          assertNull(shown)

          answer.complete(Unit)
          settle()
          assertEquals("Boston", shown)
        } finally {
          composition.dispose()
          recomposer.cancel()
          runner.cancel()
        }
      }
    }
  }
}
