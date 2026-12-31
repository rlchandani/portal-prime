/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito

/** Runs the real refresh boundary; only worker admission and Android scheduling are substituted. */
class FaceRendererWeatherAdmissionTest {
  @Test fun faceWithoutWeatherDoesNotAdmitIoOrScheduleRefresh() = fixture(false) { f ->
    repeat(3) { f.refresh.run() }
    Mockito.verify(f.io, Mockito.never()).submit(Mockito.any(Runnable::class.java))
    Mockito.verify(f.handler, Mockito.never())
        .postDelayed(Mockito.any(Runnable::class.java), Mockito.anyLong())
    assertNull(field(f.renderer, "weatherRequest").get(f.renderer))
  }

  @Test fun visibleWeatherKeepsItsExistingSingleInFlightRequestAndRefreshCadence() = fixture(true) { f ->
    f.refresh.run()
    f.refresh.run()
    Mockito.verify(f.io, Mockito.times(1)).submit(Mockito.any(Runnable::class.java))
    Mockito.verify(f.handler, Mockito.times(2)).postDelayed(f.refresh, 30 * 60_000L)
    assertSame(f.request, field(f.renderer, "weatherRequest").get(f.renderer))
  }

  @Test fun hiddenHostDoesNotAdmitWeatherEvenWhenItsViewIsRetained() = fixture(true) { f ->
    f.work.setHostActive(false)
    f.refresh.run()
    Mockito.verify(f.io, Mockito.never()).submit(Mockito.any(Runnable::class.java))
    Mockito.verify(f.handler, Mockito.never())
        .postDelayed(Mockito.any(Runnable::class.java), Mockito.anyLong())
  }

  @Test fun aNewWeatherLocationDropsTheOldCityAndFetchesAgain() = fixture(true) { f ->
    f.refresh.run()
    field(f.renderer, "weatherText").set(f.renderer, "old city")
    Weather.onPlaceChanged(ScreensaverTestPrefs().also {
      Mockito.`when`(it.context.getSharedPreferences("immortal_weather", Context.MODE_PRIVATE)).thenReturn(it)
    }.context)
    f.refresh.run()
    Mockito.verify(f.request).cancel(true)
    Mockito.verify(f.io, Mockito.times(2)).submit(Mockito.any(Runnable::class.java))
    assertEquals("", field(f.renderer, "weatherText").get(f.renderer))
    f.refresh.run() // the same place again keeps the request in flight
    Mockito.verify(f.io, Mockito.times(2)).submit(Mockito.any(Runnable::class.java))
  }

  @Test fun aFailedReadIsRepeatedSoonAndWhenTheNetworkReturnsButNotWhileHidden() {
    val answers = arrayListOf("", "", "rain 18")
    val context = Mockito.mock(Context::class.java)
    Mockito.mockStatic(Looper::class.java).use { loops ->
      loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(Mockito.mock(Looper::class.java))
      Mockito.mockConstruction(Handler::class.java) { h, _ ->
        Mockito.`when`(h.post(Mockito.any(Runnable::class.java))).thenAnswer { it.getArgument<Runnable>(0).run(); true }
      }.use { handlers ->
        val renderer = FaceRenderer(context, weatherFetch = { answers.removeAt(0) }, elapsedRealtime = { 0L })
        try {
          val f = Fixture(renderer, handlers.constructed().single(), visible = true)
          Mockito.`when`(f.io.submit(Mockito.any(Runnable::class.java))).thenAnswer {
            it.getArgument<Runnable>(0).run(); f.request
          }
          fun posts(): List<Pair<Runnable, Long>> = Mockito.mockingDetails(f.handler).invocations
              .filter { it.method.name == "postDelayed" }.map { it.getArgument<Runnable>(0) to it.getArgument<Long>(1) }
          f.refresh.run()
          f.refresh.run()
          assertEquals(listOf(f.refresh to 60_000L, f.refresh to 120_000L), posts())
          NetworkReturns.note()
          val (back, delay) = posts().last()
          assertEquals(0L, delay)
          back.run()
          assertEquals("rain 18", field(renderer, "weatherText").get(renderer))
          assertEquals(f.refresh to 30 * 60_000L, posts().last())
          answers += ""
          f.refresh.run()
          renderer.setHostActive(false)
          val before = posts().size
          NetworkReturns.note()
          assertEquals("hidden: nobody listens", before, posts().size)
          assertEquals("the last reading waits for the face", "rain 18", field(renderer, "weatherText").get(renderer))
        } finally { renderer.stop() }
      }
    }
  }

  private class Fixture(val renderer: FaceRenderer, val handler: Handler, visible: Boolean) {
    val work = field(renderer, "work").get(renderer) as FaceRendererWorkState
    val io = Mockito.mock(ExecutorService::class.java)
    val request = Mockito.mock(Future::class.java)
    val refresh = field(renderer, "refreshWeather").get(renderer) as Runnable

    init {
      work.start()
      field(renderer, "io").set(renderer, io)
      field(renderer, "weatherView").set(renderer,
          if (visible) Mockito.mock(TextView::class.java) else null)
      Mockito.`when`(io.submit(Mockito.any(Runnable::class.java))).thenReturn(request)
    }
  }

  private fun fixture(visible: Boolean, test: (Fixture) -> Unit) {
    val context = Mockito.mock(Context::class.java)
    val main = Mockito.mock(Looper::class.java)
    Mockito.mockStatic(Looper::class.java).use { loops ->
      loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(main)
      Mockito.mockConstruction(Handler::class.java).use { handlers ->
        val renderer = FaceRenderer(context)
        try { test(Fixture(renderer, handlers.constructed().single(), visible)) }
        finally { renderer.stop() }
      }
    }
  }

  private companion object {
    fun field(value: Any, name: String) =
        value.javaClass.getDeclaredField(name).apply { isAccessible = true }
  }
}
