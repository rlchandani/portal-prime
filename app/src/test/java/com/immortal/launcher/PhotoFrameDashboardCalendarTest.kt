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
    assertEquals("Today", label(at(19, 22), at(20, 14)))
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
