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
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

/** The photo dashboard's "Next" line comes from the household's linked calendar. */
class PhotoFrameDashboardCalendarTest {
  private val minute = 60_000L
  private val hour = 60 * minute
  private val day = 24 * hour
  private val locale = Locale.getDefault()
  private fun at(dayOfMonth: Int, hourOfDay: Int): Long = Calendar.getInstance().apply {
    clear(); set(2026, Calendar.OCTOBER, dayOfMonth, hourOfDay, 0, 0)
  }.timeInMillis

  @Before fun english() { Locale.setDefault(Locale.US) }
  @After fun reset() { Locale.setDefault(locale); GuestMode.set(GuestModeState.OFF) }

  private fun label(start: Long, end: Long, allDay: Boolean = false, use24: Boolean = false): String =
      PhotoFrameDashboard.whenLabel(CalendarFeed.Event(start, end, "x", allDay), at(20, 12), use24)

  @Test fun theLineSaysWhichDayUnlessItIsToday() {
    assertEquals("3:00 PM", label(at(20, 15), at(20, 16)))
    assertEquals("15:00", label(at(20, 15), at(20, 16), use24 = true))
    assertEquals("Oct 28, 3:00 PM", label(at(28, 15), at(28, 16)))
    assertEquals("Oct 28", label(at(28, 0), at(29, 0), allDay = true))
    assertEquals("Today", label(at(20, 0), at(21, 0), allDay = true))
    assertEquals("a week that began before today", "Today", label(at(18, 0), at(25, 0), allDay = true))
    assertEquals("tomorrow", "Tomorrow, 9:00 AM", label(at(21, 9), at(21, 10)))
    assertEquals("in five days", "Sun 09:00", label(at(25, 9), at(25, 10), use24 = true))
    assertEquals("the last weekday", "Mon 9:00 AM", label(at(26, 9), at(26, 10)))
    assertEquals("today's weekday, a week ahead", "Oct 27, 9:00 AM", label(at(27, 9), at(27, 10)))
    assertEquals(listOf("Tomorrow", "Mon", "Oct 27"), listOf(21, 26, 27).map { label(at(it, 0), at(it + 1, 0), allDay = true) })
    assertEquals("midnight tonight is tomorrow", "Tomorrow, 12:00 AM", label(at(21, 0), at(21, 1)))
    assertEquals("last midnight is today", "12:00 AM", label(at(20, 0), at(20, 14)))
  }

  @Test fun whatBeganBeforeTodaySaysUntilWhen() {
    assertEquals("Now · until 2:00 PM", label(at(19, 22), at(20, 14)))
    assertEquals("Now · until 14:00", label(at(19, 22), at(20, 14), use24 = true))
    assertEquals("until midnight tonight", "Now · until 12:00 AM", label(at(19, 22), at(21, 0)))
    assertEquals("another day", "Now · until Thu 9:00 AM", label(at(18, 22), at(22, 9)))
    assertEquals("Now · until tomorrow, 9:00 AM", label(at(19, 22), at(21, 9)))
    assertEquals("a week ahead", "Now · until Oct 27, 9:00 AM", label(at(19, 22), at(27, 9)))
    assertEquals("no usable end", "Now", label(at(19, 22), at(19, 22)))
  }

  private fun <T> inZone(id: String, test: () -> T): T {
    val before = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone(id))
    try { return test() } finally { TimeZone.setDefault(before) }
  }

  /** The night of 1 November 2026 has 25 hours in New York, that of 8 March 23. */
  @Test fun theDayIsRightWhereTheClockChanges() = inZone("America/New_York") {
    fun ms(month: Int, day: Int, hour: Int, minute: Int = 0) = Calendar.getInstance().apply {
      clear(); set(2026, month, day, hour, minute, 0)
    }.timeInMillis
    fun label(start: Long, end: Long, now: Long) = PhotoFrameDashboard.whenLabel(CalendarFeed.Event(start, end, "x", false), now, false)
    val fall = ms(Calendar.NOVEMBER, 1, 0, 30)
    assertEquals("23 hours on, still today", "11:15 PM", label(ms(Calendar.NOVEMBER, 1, 23, 15), ms(Calendar.NOVEMBER, 2, 0), fall))
    assertEquals("Now · until 11:00 AM", label(ms(Calendar.OCTOBER, 31, 22), ms(Calendar.NOVEMBER, 1, 11), fall))
    val spring = ms(Calendar.MARCH, 7, 23, 30)
    assertEquals("Tomorrow, 9:00 AM", label(ms(Calendar.MARCH, 8, 9), ms(Calendar.MARCH, 8, 10), spring))
    assertEquals("Tomorrow, 12:15 AM", label(ms(Calendar.MARCH, 9, 0, 15), ms(Calendar.MARCH, 9, 1), ms(Calendar.MARCH, 8, 0, 30)))
  }

  /** Android keeps all-day events as midnights in UTC, which is another day's evening west of it. */
  @Test fun theDevicesAllDayEventsKeepTheirDate() {
    fun utc(day: Int) = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(2026, Calendar.OCTOBER, day) }.timeInMillis
    fun allDay(day: Int) = CalendarEvent(day.toLong(), "All day", utc(day), utc(day + 1), true)
    for (zone in listOf("America/Los_Angeles", "UTC", "Asia/Tokyo")) inZone(zone) {
      fun label(day: Int) = PhotoFrameDashboard.whenLabel(PhotoFrameDashboard.fromDevice(allDay(day)), at(20, 18), false)
      assertEquals(zone, listOf("Today", "Tomorrow", "Sun"), listOf(20, 21, 25).map(::label))
    }
    inZone("America/Los_Angeles") {
      val dinner = CalendarEvent(1L, "Dinner", at(20, 19), at(20, 20), false)
      assertEquals("tonight comes before tomorrow", dinner, PhotoFrameDashboard.nextOnDevice(listOf(allDay(21), dinner), at(20, 18)))
    }
    inZone("Asia/Tokyo") {
      assertEquals("yesterday's is over", allDay(20), PhotoFrameDashboard.nextOnDevice(listOf(allDay(19), allDay(20)), at(20, 7)))
    }
    assertNull(PhotoFrameDashboard.nextOnDevice(emptyList(), at(20, 7)))
  }

  /** What the real card writes on its event line, and the reads it queued; [device] is the device calendar's event. */
  private fun card(linked: PhotoFrameDashboard.Linked?, device: CalendarEvent?): List<String> {
    val work = ArrayList<Runnable>()
    val card = PhotoFrameDashboard(PrefsPortal().context, Mockito.mock(PhotoFrameViews::class.java), io = { Executor { work += it } },
        post = { r, delay -> if (delay == 0L) r.run() }, enabled = { true }, nightPhoto = { false }, nextEvent = { device },
        linked = { linked })
    fun set(name: String, value: Any) =
        PhotoFrameDashboard::class.java.getDeclaredField(name).apply { isAccessible = true }.set(card, value)
    val line = Mockito.mock(TextView::class.java)
    listOf("dashClock", "dashDate", "dashWeather", "dashAlmanac").forEach { set(it, Mockito.mock(TextView::class.java)) }
    set("dashEvent", line)
    set("laidOut", LayoutClass.LARGE)
    val animator = Mockito.mock(ViewPropertyAnimator::class.java, Mockito.RETURNS_SELF)
    set("panel", Mockito.mock(View::class.java).also { Mockito.`when`(it.animate()).thenReturn(animator) })
    Mockito.mockStatic(DateFormat::class.java).use { formats ->
      formats.`when`<String> { DateFormat.getBestDateTimePattern(Mockito.any(), Mockito.anyString()) }.thenReturn("EEEE, MMMM d")
      card.cycle.run()
      work.drop(1).forEach { it.run() } // The first is the almanac's.
    }
    val calls = Mockito.mockingDetails(line).invocations.toList()
    val texts = calls.filter { it.method.name == "setText" }.map { it.arguments[0].toString() }
    val shown = calls.last { it.method.name == "setVisibility" }.arguments[0] == View.VISIBLE
    assertEquals("a line is shown exactly when it has a text", texts.isNotEmpty(), shown)
    return texts
  }

  @Test fun theLinkedCalendarComesBeforeTheDevices() {
    val now = System.currentTimeMillis()
    val device = CalendarEvent(1L, "Device", now + hour, now + 2 * hour, false)
    val dentist = CalendarFeed.Event(now - minute, now + hour, "Dentist", false)
    assertTrue(card(PhotoFrameDashboard.Linked(dentist), device).single().endsWith(" · Dentist"))
    assertEquals("nothing coming or unreadable: no line", emptyList<String>(), card(PhotoFrameDashboard.Linked(null), device))
    assertTrue("not linked", card(null, device).single().endsWith(" · Device"))
  }

  @Test fun aTripOnTheDeviceDoesNotHideTonightsDinner() {
    val now = at(20, 12)
    val dinner = CalendarEvent(2L, "Dinner", at(20, 19), at(20, 21), false)
    for (allDay in listOf(true, false)) {
      val trip = CalendarEvent(1L, "Trip", at(18, 8), at(24, 8), allDay)
      assertEquals("all day: $allDay", dinner, PhotoFrameDashboard.nextOnDevice(listOf(trip, dinner), now))
      assertEquals("only the trip, all day: $allDay", trip, PhotoFrameDashboard.nextOnDevice(listOf(trip), now))
    }
  }

  @Test fun theDevicesEventSaysItsDayToo() {
    val now = System.currentTimeMillis()
    fun line(begin: Long, end: Long, title: String = "Dentist") = card(null, CalendarEvent(1L, title, begin, end, false)).single()
    fun day(ms: Long) = java.text.SimpleDateFormat("EEE h:mm a", Locale.US).format(java.util.Date(ms))
    assertEquals("Next: ${day(now + 5 * day)} · Dentist", line(now + 5 * day, now + 5 * day + hour))
    assertEquals("Next: Now · until ${day(now + 3 * day)} · Dentist", line(now - 2 * day, now + 3 * day))
    assertEquals("Next: ${day(now + 5 * day)} · Private", line(now + 5 * day, now + 5 * day + hour, "Private: surprise"))
  }

  // --- what the frame hands over ---------------------------------------------------------------

  private var feed = CalendarFeed.Result(emptyList(), unavailable = true)

  private fun frame(extra: Map<String, Any?> = emptyMap(), test: (PhotoFrameGoldenRig) -> Unit) {
    val rig = PhotoFrameGoldenRig(mapOf<String, Any?>("mode" to ScreensaverConfig.MODE_CLASSIC, "ambient_dashboard" to true,
        "calendar_url" to "https://cal.test/a.ics") + extra)
    try {
      rig.calendarFeed { feed }
      rig.create(); rig.buildQuietly(); rig.start()
      test(rig)
    } finally { rig.close() }
  }

  /** The calendar's read is queued before the weather's; that one is left out. */
  private fun PhotoFrameGoldenRig.readCalendar() {
    val queue = workers.getValue("meta").queue
    queue.removeFirst().run()
    queue.clear()
    advance(0)
  }

  private fun handedOver(rig: PhotoFrameGoldenRig): PhotoFrameDashboard.Linked? =
      PhotoFrameController::class.java.getDeclaredMethod("dashboardCalendar").apply { isAccessible = true }
          .invoke(rig.controller) as PhotoFrameDashboard.Linked?

  private fun calendarPanel(rig: PhotoFrameGoldenRig): LinearLayout =
      PhotoFrameController::class.java.getDeclaredField("calendar").apply { isAccessible = true }.get(rig.controller)
          .let { panel -> PhotoFrameCalendarPanel::class.java.getDeclaredField("panel").apply { isAccessible = true }.get(panel) as LinearLayout }

  @Test fun theFamilysNextEventIsHandedOverCovered() {
    val now = System.currentTimeMillis()
    val week = CalendarFeed.Event(now - day, now + 5 * day, "Holiday week", true)
    val secret = CalendarFeed.Event(now - minute, now + hour, "Private: surprise", false, "Town hall")
    feed = CalendarFeed.Result(listOf(week, secret))
    frame(mapOf("calendar_enabled" to false)) { rig ->
      assertNull("not read yet", handedOver(rig)!!.next)
      rig.readCalendar()
      assertEquals("an appointment comes before a week", WhosThereContent.forShared(secret), handedOver(rig)!!.next)
      assertFalse("the switched-off panel stays off", calendarPanel(rig).visibility == View.VISIBLE)
      GuestMode.set(GuestModeState(active = true, untilMs = null))
      assertNull("a guest", handedOver(rig)!!.next)
      GuestMode.set(GuestModeState.OFF)
    }
    feed = CalendarFeed.Result(listOf(week))
    frame { rig -> rig.readCalendar(); assertEquals("only an all-day event", week, handedOver(rig)!!.next) }
  }

  @Test fun anUnreadableCalendarHasNoLineAndNoLinkLeavesTheDevices() {
    frame { rig -> rig.readCalendar(); assertNull(handedOver(rig)!!.next) }
    frame(mapOf("calendar_url" to null)) { rig -> assertNull(handedOver(rig)) }
  }
}
