/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.text.format.DateFormat
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito

/** Runs the photo screensaver's real calendar panel: what it writes for an event marked private. */
class PhotoFrameCalendarPrivacyTest {
  private val noon = Calendar.getInstance().apply {
    set(2026, Calendar.OCTOBER, 20, 12, 0, 0); set(Calendar.MILLISECOND, 0)
  }.timeInMillis
  private val secret = CalendarFeed.Event(noon + HOUR, noon + 2 * HOUR, "Private: surprise", false, "Town hall")
  private val lunch = CalendarFeed.Event(noon + 3 * HOUR, noon + 4 * HOUR, "Lunch", false)

  private fun time(event: CalendarFeed.Event) = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(event.startMillis))

  @Test fun theCardOverThePhotosKeepsOnlyTheTime() {
    assertEquals(listOf(time(secret), "Private", time(lunch), "Lunch"), card(PhotoFrameAgenda(events = listOf(secret, lunch), answered = true)))
  }

  @Test fun theCardSaysNothingScheduledOnlyWhenThatIsKnown() {
    val good = PhotoFrameAgenda().after(CalendarFeed.Result(emptyList()), 0L)
    val failed = CalendarFeed.Result(emptyList(), unavailable = true)
    val breakfast = CalendarFeed.Event(noon - 3 * HOUR, noon - HOUR, "Breakfast", false)
    assertEquals(listOf("Nothing scheduled"), card(good))
    assertEquals("the first read is out", emptyList<String>(), card(PhotoFrameAgenda()))
    assertEquals(listOf("Calendar unavailable"), card(PhotoFrameAgenda().after(failed, 0L)))
    assertEquals("a kept event", listOf(time(lunch), "Lunch"),
        card(good.after(CalendarFeed.Result(listOf(breakfast, lunch)), 0L).after(failed, 0L)))
    assertEquals("over by now", listOf("Calendar unavailable"),
        card(good.after(CalendarFeed.Result(listOf(breakfast)), 0L).after(failed, 0L)))
  }

  /** What the card over the photos writes below its header. */
  private fun card(agenda: PhotoFrameAgenda): List<String> {
    val written = ArrayList<TextView>()
    val views = Mockito.mock(PhotoFrameViews::class.java)
    Mockito.`when`(views.text(Mockito.anyFloat(), Mockito.anyInt(), Mockito.anyBoolean())).thenAnswer {
      Mockito.mock(TextView::class.java).also { written += it }
    }
    Mockito.mockConstruction(LinearLayout::class.java).use {
      Mockito.mockConstruction(LinearLayout.LayoutParams::class.java).use {
        Mockito.mockConstruction(FrameLayout.LayoutParams::class.java).use { render(views, split = null, agenda = agenda) }
      }
    }
    return written.flatMap(::texts)
  }

  @Test fun splitGlanceAndTheNightPhotoKeepOnlyTheTimeOfTheNextEvent() {
    val split = Mockito.mock(SplitGlancePanel::class.java)
    render(Mockito.mock(PhotoFrameViews::class.java), split)
    Mockito.verify(split).setNext("Private", time(secret))
  }

  private fun render(views: PhotoFrameViews, split: SplitGlancePanel?,
      agenda: PhotoFrameAgenda = PhotoFrameAgenda(events = listOf(secret, lunch), answered = true)) {
    val clock = object : PhotoFrameClock {
      override fun wallMs() = noon
      override fun uptimeMs() = 0L
    }
    val panel = PhotoFrameCalendarPanel(PrefsPortal().context, views, clock,
        settings = { ScreensaverConfig.Settings(calendarUrl = "https://example.test/calendar.ics") },
        testSource = { false }, featureOwnsScreen = { split != null }, splitPanel = { split })
    set(panel, "panel", Mockito.mock(LinearLayout::class.java))
    set(panel, "header", Mockito.mock(TextView::class.java))
    set(panel, "rows", Mockito.mock(LinearLayout::class.java))
    panel.agenda = agenda
    Mockito.mockStatic(DateFormat::class.java).use { panel.render() }
  }

  private fun texts(view: TextView): List<String> = Mockito.mockingDetails(view).invocations
      .filter { it.method.name == "setText" }.map { it.arguments[0].toString() }

  private fun set(panel: PhotoFrameCalendarPanel, name: String, value: Any) {
    PhotoFrameCalendarPanel::class.java.getDeclaredField(name).apply { isAccessible = true; set(panel, value) }
  }

  private companion object {
    const val HOUR = 3_600_000L
  }
}
