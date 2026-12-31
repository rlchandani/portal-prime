/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.text.format.DateFormat
import android.view.View
import android.view.ViewPropertyAnimator
import android.widget.TextView
import java.util.Calendar
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.stubbing.Answer

/** The screensaver's card stays 9 s: when a minute ends meanwhile, its lines follow. */
class PhotoFrameDashboardMinuteTest {
  private var now = at(20, 11, 9, 55)
  private var next: CalendarFeed.Event? = null
  /** What is queued on the main thread, with the wall time it is due. */
  private val queue = ArrayList<Pair<Long, Runnable>>()
  private val lines = listOf("dashClock", "dashDate", "dashWeather", "dashEvent", "dashAlmanac").associateWith { line() }

  private val card = PhotoFrameDashboard(PrefsPortal().context, Mockito.mock(PhotoFrameViews::class.java), io = { Executor { } },
      post = { r, delay -> queue += now + delay to r }, enabled = { true }, nightPhoto = { false },
      linked = { PhotoFrameDashboard.Linked(next) }, remove = { r -> queue.removeAll { it.second === r } }, wallMs = { now },
  ).also { card ->
    fun set(name: String, value: Any) =
        PhotoFrameDashboard::class.java.getDeclaredField(name).apply { isAccessible = true }.set(card, value)
    lines.forEach { (name, line) -> set(name, line) }
    set("laidOut", LayoutClass.LARGE)
    val animator = Mockito.mock(ViewPropertyAnimator::class.java, Mockito.RETURNS_SELF)
    set("panel", Mockito.mock(View::class.java).also { Mockito.`when`(it.animate()).thenReturn(animator) })
  }

  /** A line that keeps its text and visibility. */
  private fun line(): TextView {
    var text: CharSequence = ""
    var visibility = View.GONE
    return Mockito.mock(TextView::class.java, Answer<Any?> { call ->
      when (call.method.name) {
        "setText" -> { text = call.arguments[0] as CharSequence; null }
        "getText" -> text
        "setVisibility" -> { visibility = call.arguments[0] as Int; null }
        "getVisibility" -> visibility
        else -> Mockito.RETURNS_DEFAULTS.answer(call)
      }
    })
  }

  private fun at(day: Int, hour: Int, minute: Int, second: Int = 0): Long =
      Calendar.getInstance().apply { clear(); set(2026, Calendar.OCTOBER, day, hour, minute, second) }.timeInMillis

  private fun said(name: String) = lines.getValue(name).text.toString()
  private fun clock(atMs: Long) = HouseholdClock.face(atMs, ImmortalSettings.use24HourClock(PrefsPortal().context))

  /** Lets [ms] go by, running what falls due. */
  private fun passTime(ms: Long) {
    val end = now + ms
    while (true) {
      val due = queue.filter { it.first <= end }.minByOrNull { it.first } ?: break
      queue.remove(due)
      now = maxOf(now, due.first)
      due.second.run()
    }
    now = end
  }

  private fun shown(test: () -> Unit) = Mockito.mockStatic(DateFormat::class.java).use { formats ->
    formats.`when`<String> { DateFormat.getBestDateTimePattern(Mockito.any(), Mockito.anyString()) }.thenReturn("EEEE, MMMM d")
    card.cycle.run()
    test()
  }

  @Test fun theClockChangesWithTheMinuteAndNotBefore() = shown {
    assertEquals(clock(at(20, 11, 9)), said("dashClock"))
    passTime(4_999)
    assertEquals(clock(at(20, 11, 9)), said("dashClock"))
    passTime(1)
    assertEquals(clock(at(20, 11, 10)), said("dashClock"))
  }

  @Test fun nothingButTheNextCardIsQueuedOnceItIsHidden() = shown {
    assertEquals("hide, the next card, the minute", 3, queue.size)
    passTime(PhotoFrameDashboard.SHOW_MS)
    assertEquals(listOf(card.cycle), queue.map { it.second })
    passTime(60_000)
    assertEquals("a hidden card's clock stands still", clock(at(20, 11, 10)), said("dashClock"))
  }

  @Test fun theNextCardFollowsItsMinuteAgain() = shown {
    passTime(PhotoFrameDashboard.EVERY_MS)
    assertEquals(clock(now), said("dashClock"))
    assertEquals("one minute callback, not two", 3, queue.size)
  }

  @Test fun stoppingTheFrameTakesTheMinuteAndTheNextCardBack() = shown {
    card.stop()
    assertEquals("only the hide of this card, which the frame's queue drops", 1, queue.size)
    assertTrue(queue.none { it.second === card.cycle })
  }

  @Test fun aFrameThatComesBackCatchesUpAtOnce() = shown {
    now = at(20, 11, 30, 20) // its queue stood still
    card.followMinute()
    assertEquals(clock(now), said("dashClock"))
    assertEquals("aimed at the next full minute", 1, queue.count { it.first == at(20, 11, 31) })
  }

  @Test fun aHiddenCardIsNotWokenByTheFrameComingBack() {
    card.followMinute()
    assertTrue(queue.isEmpty())
    assertEquals("", said("dashClock"))
  }

  @Test fun atMidnightTheDateAndTheDayOfTheNextEventChangeToo() {
    now = at(20, 23, 59, 55)
    next = CalendarFeed.Event(at(21, 9, 0), at(21, 10, 0), "Dentist", false)
    shown {
      val date = said("dashDate")
      assertTrue(said("dashEvent"), said("dashEvent").startsWith("Next: Tomorrow, "))
      passTime(5_000)
      assertNotEquals(date, said("dashDate"))
      assertEquals(clock(at(21, 0, 0)), said("dashClock"))
      assertTrue(said("dashEvent"), said("dashEvent").endsWith(" · Dentist") && "Tomorrow" !in said("dashEvent"))
    }
  }

  @Test fun anEventThatIsOverLeavesItsPlaceEmpty() {
    next = CalendarFeed.Event(at(20, 10, 0), at(20, 11, 10), "Dentist", false)
    shown {
      assertEquals(View.VISIBLE, lines.getValue("dashEvent").visibility)
      next = null // what the calendar says from 11:10 on
      passTime(5_000)
      assertEquals("the lines around it don't move", View.INVISIBLE, lines.getValue("dashEvent").visibility)
    }
  }
}
