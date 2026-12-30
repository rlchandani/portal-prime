/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The photo frame's calendar keeps what it had when a read fails, and says so when it knows nothing. */
class PhotoFrameAgendaTest {
  private val minute = 60_000L
  private val now = System.currentTimeMillis()
  private val lunch = CalendarFeed.Event(now + 60 * minute, now + 120 * minute, "Lunch", false)
  private val dinner = CalendarFeed.Event(now + 180 * minute, now + 240 * minute, "Dinner", false)
  private val failed = CalendarFeed.Result(emptyList(), unavailable = true)
  private fun good(vararg events: CalendarFeed.Event): CalendarFeed.Result = CalendarFeed.Result(events.toList())

  @Test fun failuresWaitLongerEachTimeAndTheNetworkStartsThemOver() {
    var agenda = PhotoFrameAgenda("a").after(good(lunch))
    assertEquals(30 * minute, agenda.waitMs(30 * minute))
    val waits = (1..6).map { agenda = agenda.after(failed); agenda.waitMs(30 * minute) / minute }
    assertEquals(listOf(1L, 2L, 4L, 8L, 15L, 15L), waits)
    agenda = agenda.networkReturned()
    assertTrue("still not read", agenda.unavailable)
    assertEquals(minute, agenda.after(failed).waitMs(30 * minute))
    assertEquals(listOf(lunch), agenda.events)
    assertEquals("the reader's own saved events count", listOf(dinner), agenda.after(failed.copy(events = listOf(dinner))).events)
  }

  @Test fun eventsStayForADayAfterTheLastGoodReadAndNotLonger() {
    val day = CalendarFeedDisk.MAX_AGE_MS
    val nextWeek = CalendarFeed.Event(now + 7 * day, now + 7 * day + minute, "Trip", false)
    var agenda = PhotoFrameAgenda("a").after(good(nextWeek), nowMs = 5L)
    agenda = agenda.after(failed, nowMs = 5L + day - 1)
    assertEquals(listOf(nextWeek), agenda.events)
    agenda = agenda.after(failed, nowMs = 5L + day)
    assertEquals("a failure doesn't make them younger", emptyList<CalendarFeed.Event>(), agenda.events)
    assertEquals("Calendar unavailable", agenda.emptyText(now))
  }

  @Test fun savedEventsAfterARestartGoWhenTheReaderLetsThemGo() {
    val restarted = PhotoFrameAgenda("a").after(failed.copy(events = listOf(dinner)), nowMs = 5L)
    assertEquals(listOf(dinner), restarted.events)
    assertTrue(restarted.unavailable)
    assertEquals(emptyList<CalendarFeed.Event>(), restarted.after(failed, nowMs = 6L).events)
  }

  @Test fun anotherCalendarStartsEmpty() {
    val agenda = PhotoFrameAgenda("a").after(good(lunch))
    assertEquals(agenda, agenda.of("a"))
    assertEquals(emptyList<CalendarFeed.Event>(), agenda.of("b").events)
    assertNull(agenda.of("b").emptyText(now))
  }

  private var asked = ArrayList<String>()
  private var answer: (String) -> CalendarFeed.Result = { failed }

  /** A running frame with a linked calendar whose first read is out. */
  private fun frame(block: (PhotoFrameGoldenRig) -> Unit) {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to ScreensaverConfig.MODE_SMART, "calendar_url" to "https://cal.test/a.ics"))
    try {
      rig.calendarFeed { url -> asked += url; answer(url) }
      rig.create(); rig.buildQuietly(); rig.start(); rig.deliver()
      block(rig)
    } finally { rig.close() }
  }

  private fun agenda(rig: PhotoFrameGoldenRig): PhotoFrameAgenda =
      (PhotoFrameController::class.java.getDeclaredField("calendar").apply { isAccessible = true }
          .get(rig.controller) as PhotoFrameCalendarPanel).agenda

  /** Runs the calendar's read, which is queued before the weather's; that one is left out. */
  private fun PhotoFrameGoldenRig.readCalendar() {
    val queue = workers.getValue("meta").queue
    queue.removeFirst().run()
    queue.clear()
    advance(0)
  }

  private fun PhotoFrameGoldenRig.readsOut(): Int = workers.getValue("meta").queue.size

  @Test fun eventsStayWhileTheCalendarCannotBeRead() = frame { rig ->
    answer = { good(lunch) }
    assertFalse(agenda(rig).answered)
    rig.readCalendar()
    assertEquals(listOf(lunch), agenda(rig).events)
    answer = { failed }
    rig.advance(30 * minute); rig.readCalendar()
    assertEquals(listOf(lunch), agenda(rig).events)
    assertTrue(agenda(rig).unavailable)
    answer = { good(dinner) }
    rig.advance(minute)
    assertEquals("asked again after a minute", 1, rig.readsOut())
    rig.readCalendar()
    assertEquals(listOf(dinner), agenda(rig).events)
    assertFalse(agenda(rig).unavailable)
    NetworkReturns.note(); rig.advance(0)
    assertEquals("a good read isn't repeated for the network", 0, rig.readsOut())
  }

  @Test fun aCalendarThatFailsFromTheStartIsAskedWhenTheNetworkReturns() = frame { rig ->
    rig.readCalendar()
    assertEquals("Calendar unavailable", agenda(rig).emptyText(now))
    rig.advance(minute); rig.readCalendar()
    rig.advance(minute)
    assertEquals("the second wait is longer", 0, rig.readsOut())
    NetworkReturns.note(); rig.advance(0)
    assertEquals(1, rig.readsOut())
    rig.readCalendar()
    rig.advance(minute)
    assertEquals("and the waits begin again", 1, rig.readsOut())
  }

  @Test fun aNetworkThatCameAndWentWhileTheFrameWasDarkIsAnsweredOnce() = frame { rig ->
    rig.readCalendar()
    rig.hostActive(false)
    repeat(5) { NetworkReturns.note() }
    rig.advance(0)
    assertEquals("not while dark", 0, rig.readsOut())
    rig.hostActive(true); rig.advance(0)
    assertEquals(1, rig.readsOut())
  }

  @Test fun theAnswerOfTheFormerCalendarIsDropped() = frame { rig ->
    answer = { url -> if (url.endsWith("a.ics")) good(lunch) else good(dinner) }
    rig.reconfigure(mapOf("calendar_url" to "https://cal.test/b.ics"))
    rig.readCalendar()
    assertEquals(emptyList<CalendarFeed.Event>(), agenda(rig).events)
    rig.readCalendar()
    assertEquals(listOf("https://cal.test/a.ics", "https://cal.test/b.ics"), asked.toList())
    assertEquals(listOf(dinner), agenda(rig).events)
  }

  @Test fun anAnswerAfterTheShowIsIgnored() = frame { rig ->
    rig.readCalendar()
    rig.advance(minute)
    val job = rig.workers.getValue("meta").queue.first()
    answer = { good(lunch) }
    rig.stop()
    job.run()
    NetworkReturns.note(); rig.advance(60 * minute)
    assertEquals(emptyList<CalendarFeed.Event>(), agenda(rig).events)
    assertEquals(2, asked.size)
  }
}
