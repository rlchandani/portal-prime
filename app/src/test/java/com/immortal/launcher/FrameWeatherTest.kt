/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The photo frame's weather is back soon after a failure or an outage, and an old reading goes. */
class FrameWeatherTest {
  private val minute = 60_000L
  private val hour = 60 * minute
  private val sunny = FrameWeather.Reading("sunny 21")
  private val rain = FrameWeather.Reading("rain 18")

  /** The owner of a line: a queue in virtual time and reads that wait for the test's answer. */
  private inner class Line(eager: Boolean = true) {
    var now = 0L
    private val queue = ArrayList<Pair<Long, Runnable>>()
    val reads = ArrayList<(FrameWeather.Answer) -> Unit>()
    var shown: FrameWeather.Reading? = null
    private val refresh: Runnable = Runnable { ask() }
    val weather: FrameWeather = FrameWeather(30 * minute, { now }, refresh,
        post = { task, delay -> queue += now + delay to task },
        remove = { task -> queue.removeAll { it.second === task } },
        read = { reads += it }, show = { shown = it }, eager = { eager })

    fun ask() { weather.ask() }

    fun advance(ms: Long) {
      val until = now + ms
      while (true) {
        val next = queue.filter { it.first <= until }.minByOrNull { it.first } ?: break
        queue.remove(next)
        now = maxOf(now, next.first)
        next.second.run()
      }
      now = until
    }

    fun answer(reading: FrameWeather.Reading?, fahrenheit: Boolean? = false, atMs: Long = now) {
      reads.last()(FrameWeather.Answer(reading, atMs, fahrenheit))
      advance(0)
    }

    /** Minutes until the next read begins. */
    fun untilNextRead(): Long {
      val before = reads.size
      val from = now
      while (reads.size == before) { check(now - from < 5 * hour); advance(minute) }
      return (now - from) / minute
    }

    fun stop() { weather.end(); queue.clear() }
  }

  private fun line(eager: Boolean = true, test: (Line) -> Unit) {
    val line = Line(eager)
    try { line.ask(); test(line) } finally { line.stop() }
  }

  @Test fun failuresWaitAsOnHomeUntilOneSucceeds() = line { l ->
    val waits = (1..6).map { l.answer(null); l.untilNextRead() }
    assertEquals(listOf(1L, 2L, 4L, 8L, 15L, 15L), waits)
    l.answer(sunny)
    assertEquals(sunny, l.shown)
    assertEquals(30L, l.untilNextRead())
    l.answer(null)
    assertEquals("kept", sunny, l.shown)
    assertEquals("and the steps begin again", 1L, l.untilNextRead())
  }

  @Test fun theNetworkEndsAWaitOnlyAfterAFailure() = line { l ->
    repeat(3) { l.answer(null); l.untilNextRead() }
    l.answer(null)
    val before = l.reads.size
    repeat(3) { NetworkReturns.note() }
    l.advance(0)
    assertEquals("one read, however often it came", before + 1, l.reads.size)
    l.answer(null)
    assertEquals(1L, l.untilNextRead())
    l.answer(sunny)
    NetworkReturns.note(); l.advance(0)
    assertEquals("good weather isn't read again", before + 2, l.reads.size)
  }

  @Test fun aReturnDuringAReadThatFailsAsksAgainAtOnce() = line { l ->
    NetworkReturns.note(); l.advance(0)
    assertEquals("not two at once", 1, l.reads.size)
    l.answer(null)
    assertEquals(2, l.reads.size)
    l.answer(null)
    assertEquals(2, l.reads.size)
  }

  @Test fun nothingHappensAfterTheEnd() = line { l ->
    l.answer(sunny); l.advance(30 * minute); l.answer(null)
    l.advance(minute)
    val late = l.reads.last()
    val before = l.reads.size
    l.stop()
    late(FrameWeather.Answer(rain, l.now, false))
    NetworkReturns.note()
    l.advance(5 * hour)
    assertEquals(before, l.reads.size)
    assertEquals(sunny, l.shown)
    l.ask()
    assertEquals("back on screen: read at once", before + 1, l.reads.size)
    assertNull("what is hours old isn't shown meanwhile", l.shown)
  }

  @Test fun aReadingGoesAfterThreeHours() = line { l ->
    l.answer(sunny)
    var goneAt = -1L
    while (l.now < 4 * hour && goneAt < 0) {
      val reads = l.reads.size
      l.advance(minute)
      if (l.reads.size > reads) l.answer(null)
      if (l.shown == null) goneAt = l.now
    }
    assertEquals(3 * hour, goneAt)
  }

  @Test fun anAnswerThatWaitedForTheScreenHasItsOwnAge() = line { l ->
    l.advance(10 * minute)
    l.answer(sunny, atMs = 0L)
    assertEquals(20L, l.untilNextRead())
    l.now += 4 * hour
    l.answer(rain, atMs = 30 * minute)
    assertNull(l.shown)
    assertEquals("read again at once", 3, l.reads.size)
  }

  @Test fun anotherPlaceStartsFromNothing() = line { l ->
    l.answer(sunny); l.advance(30 * minute)
    val old = l.reads.last()
    l.weather.forget()
    assertNull(l.shown)
    l.ask()
    old(FrameWeather.Answer(sunny, l.now, false))
    assertNull("the old place's answer", l.shown)
    l.answer(rain)
    assertEquals(rain, l.shown)
  }

  @Test fun aReadingInTheOtherUnitIsNotKept() = line { l ->
    l.answer(sunny, fahrenheit = false); l.advance(30 * minute)
    l.answer(null, fahrenheit = true)
    assertNull(l.shown)
  }

  @Test fun aUnitChangedDuringTheReadIsReadAgain() {
    val prefs = PrefsPortal()
    val asked = ArrayList<Boolean>()
    ImmortalSettings.setWeatherUnit(prefs.context, ImmortalSettings.UNIT_C)
    val answer = FrameWeather.answer(prefs.context, { 7L }) {
      asked += ImmortalSettings.useFahrenheit(prefs.context)
      ImmortalSettings.setWeatherUnit(prefs.context, ImmortalSettings.UNIT_F)
      FrameWeather.Reading("read ${asked.size}")
    }
    assertEquals(listOf(false, true), asked)
    assertEquals(FrameWeather.Answer(FrameWeather.Reading("read 2"), 7L, true), answer)
  }

  @Test fun aLineNobodySeesIsReadNoMoreOftenThanBefore() = line(eager = false) { l ->
    l.answer(null)
    NetworkReturns.note(); l.advance(0)
    assertEquals(1, l.reads.size)
    assertEquals(30L, l.untilNextRead())
  }

  // --- the lines of the real frame -----------------------------------------------------------

  private fun frame(mode: String, extra: Map<String, Any?> = emptyMap(), test: (PhotoFrameGoldenRig, MutableList<String>) -> Unit) {
    val answers = ArrayList<String>()
    val rig = PhotoFrameGoldenRig(mapOf<String, Any?>("mode" to mode) + extra)
    try {
      rig.weatherFeed { answers.removeAt(0) }
      rig.create(); rig.buildQuietly(); rig.start()
      test(rig, answers)
    } finally { rig.close() }
  }

  private fun PhotoFrameGoldenRig.readsOut(): Int = workers.getValue("meta").queue.size

  private fun dashboardText(rig: PhotoFrameGoldenRig): String =
      (PhotoFrameController::class.java.getDeclaredField("dashboard").apply { isAccessible = true }
          .get(rig.controller) as PhotoFrameDashboard).weatherText

  @Test fun theDashboardGetsItsWeatherSoonAfterTheNetwork() =
      frame(ScreensaverConfig.MODE_CLASSIC, mapOf("ambient_dashboard" to true)) { rig, answers ->
        answers += listOf("", "", "rain 18")
        rig.drain("meta"); rig.advance(0)
        assertEquals("", dashboardText(rig))
        rig.advance(minute)
        assertEquals(1, rig.readsOut())
        rig.drain("meta"); rig.advance(0)
        NetworkReturns.note(); rig.advance(0)
        assertEquals(1, rig.readsOut())
        rig.drain("meta"); rig.advance(0)
        assertEquals("rain 18", dashboardText(rig))
        rig.stop()
        NetworkReturns.note(); rig.advance(hour)
        assertEquals(0, rig.readsOut())
      }

  @Test fun theSplitScreenKeepsItsWeatherWhenAReadFails() = frame(ScreensaverConfig.MODE_SPLIT_GLANCE) { rig, answers ->
    // The dashboard of a split screen never shows; its read only goes along.
    answers += listOf("sunny 21", "sunny 21")
    rig.drain("meta"); rig.advance(0)
    answers += listOf("", "")
    rig.advance(30 * minute); rig.drain("meta"); rig.advance(0)
    val written = rig.out.filter { it.startsWith("SplitGlancePanel1.setWeather") }
    assertTrue(written.toString(), written.isNotEmpty() && written.all { it == "SplitGlancePanel1.setWeather(\"sunny 21\")" })
    rig.advance(minute)
    assertEquals("only the split screen asks again", 1, rig.readsOut())
  }
}
