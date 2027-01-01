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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

/** Runs the photo screensaver's real calendar panel: what it writes for an event marked private. */
class PhotoFrameCalendarPrivacyTest {
  private val noon = Calendar.getInstance().apply {
    set(2026, Calendar.OCTOBER, 20, 12, 0, 0); set(Calendar.MILLISECOND, 0)
  }.timeInMillis
  private val secret = CalendarFeed.Event(noon + HOUR, noon + 2 * HOUR, "Private: surprise", false, "Town hall")
  private val lunch = CalendarFeed.Event(noon + 3 * HOUR, noon + 4 * HOUR, "Lunch", false)

  private val locale = Locale.getDefault()

  @Before fun english() { Locale.setDefault(Locale.US) }
  @After fun reset() { Locale.setDefault(locale) }

  private fun time(event: CalendarFeed.Event) = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(event.startMillis))

  @Test fun theCardOverThePhotosKeepsOnlyTheTime() {
    assertEquals(listOf(time(secret), "Private", time(lunch), "Lunch"), card(PhotoFrameAgenda(events = listOf(secret, lunch), answered = true)))
  }

  @Test fun theCardSaysNothingScheduledOnlyWhenThatIsKnown() {
    val good = PhotoFrameAgenda().after(CalendarFeed.Result(emptyList()))
    val failed = CalendarFeed.Result(emptyList(), unavailable = true)
    val breakfast = CalendarFeed.Event(noon - 3 * HOUR, noon - HOUR, "Breakfast", false)
    assertEquals(listOf("Nothing scheduled"), card(good))
    assertEquals("the first read is out", emptyList<String>(), card(PhotoFrameAgenda()))
    assertEquals(listOf("Calendar unavailable"), card(PhotoFrameAgenda().after(failed)))
    assertEquals("a kept event", listOf(time(lunch), "Lunch"),
        card(good.after(CalendarFeed.Result(listOf(breakfast, lunch))).after(failed)))
    assertEquals("over by now", listOf("Calendar unavailable"),
        card(good.after(CalendarFeed.Result(listOf(breakfast))).after(failed)))
  }

  /** What the card over the photos writes below its header. */
  private fun card(agenda: PhotoFrameAgenda, range: String = CalendarFeed.RANGE_DAY,
      sizes: MutableList<Pair<String, Float>> = ArrayList()): List<String> {
    val written = ArrayList<TextView>()
    val asked = ArrayList<Float>()
    val views = Mockito.mock(PhotoFrameViews::class.java)
    Mockito.`when`(views.text(Mockito.anyFloat(), Mockito.anyInt(), Mockito.anyBoolean())).thenAnswer {
      asked += it.getArgument<Float>(0)
      Mockito.mock(TextView::class.java).also { view -> written += view }
    }
    Mockito.mockConstruction(LinearLayout::class.java).use {
      Mockito.mockConstruction(LinearLayout.LayoutParams::class.java).use {
        Mockito.mockConstruction(FrameLayout.LayoutParams::class.java).use { render(views, split = null, agenda = agenda, range = range) }
      }
    }
    written.forEachIndexed { i, view -> texts(view).forEach { sizes += it to asked[i] } }
    return written.flatMap(::texts)
  }

  @Test fun theCardSaysHowManyEventsOfTheWeekItLeavesOut() {
    fun week(count: Int) = card(PhotoFrameAgenda(answered = true,
        events = (1..count).map { CalendarFeed.Event(noon + it * 10 * HOUR, noon + it * 10 * HOUR + HOUR, "Event $it", false) }),
        CalendarFeed.RANGE_WEEK)
    for (count in listOf(8, 14)) {
      val written = week(count)
      val rows = written.count { it.startsWith("Event ") }
      assertEquals("$written", listOfNotNull("+${count - rows} more".takeIf { rows < count }), written.filter { "more" in it })
    }
    assertEquals("the line is there", true, week(14).last().endsWith(" more"))
  }

  @Test fun theLineForTheRestHasNoLargerTextThanTheRowItReplaces() {
    val sizes = ArrayList<Pair<String, Float>>()
    card(PhotoFrameAgenda(answered = true, events = (1..14).map {
      CalendarFeed.Event(noon + it * 10 * 60_000L, noon + HOUR * 5, "Event $it", false) }), sizes = sizes)
    val row = sizes.filter { it.first.startsWith("Event ") }.minOf { it.second }
    // Both in sp, so this holds at every text size of the Portal, 1.3 included.
    assertEquals(true, sizes.single { it.first.endsWith(" more") }.second <= row)
  }

  @Test fun splitGlanceAndTheNightPhotoKeepOnlyTheTimeOfTheNextEvent() {
    val split = Mockito.mock(SplitGlancePanel::class.java)
    render(Mockito.mock(PhotoFrameViews::class.java), split)
    Mockito.verify(split).setNext("Private", time(secret))
  }

  private val overnight = CalendarFeed.Event(noon - 14 * HOUR, noon + 2 * HOUR, "Sleepover", false)

  @Test fun whatBeganYesterdayStandsUnderTodayWithItsEnd() {
    val week = CalendarFeed.Event(noon - 60 * HOUR, noon + 60 * HOUR, "Holiday week", true)
    val tomorrow = CalendarFeed.Event(noon + 21 * HOUR, noon + 22 * HOUR, "Dentist", false)
    val agenda = PhotoFrameAgenda(events = listOf(week, overnight, lunch, tomorrow), answered = true)
    for (range in listOf(CalendarFeed.RANGE_3DAY, CalendarFeed.RANGE_WEEK, CalendarFeed.RANGE_AGENDA))
      assertEquals(range, listOf("TODAY", "All day", "Holiday week", "Now", "Sleepover", "until 2:00 PM", "3:00 PM", "Lunch",
          "TOMORROW", "9:00 AM", "Dentist"), card(agenda, range))
    assertEquals("today only: no headings", listOf("Now", "Sleepover", "until 2:00 PM"),
        card(PhotoFrameAgenda(events = listOf(overnight), answered = true)))
    val secretNight = overnight.copy(title = "Private: surprise")
    assertEquals(listOf("Now", "Private", "until 2:00 PM"), card(PhotoFrameAgenda(events = listOf(secretNight), answered = true)))
  }

  @Test fun splitGlanceSaysWhichDay() {
    fun next(event: CalendarFeed.Event): String {
      val split = Mockito.mock(SplitGlancePanel::class.java)
      render(Mockito.mock(PhotoFrameViews::class.java), split, PhotoFrameAgenda(events = listOf(event), answered = true))
      return Mockito.mockingDetails(split).invocations.single { it.method.name == "setNext" }.arguments.joinToString(" | ")
    }
    assertEquals("Sleepover | Now · until 2:00 PM", next(overnight))
    assertEquals("Lunch | 3:00 PM", next(lunch))
    assertEquals("Dentist | Thu 9:00 AM", next(CalendarFeed.Event(noon + 45 * HOUR, noon + 46 * HOUR, "Dentist", false)))
  }

  private fun render(views: PhotoFrameViews, split: SplitGlancePanel?,
      agenda: PhotoFrameAgenda = PhotoFrameAgenda(events = listOf(secret, lunch), answered = true),
      range: String = CalendarFeed.RANGE_DAY) {
    val clock = object : PhotoFrameClock {
      override fun wallMs() = noon
      override fun uptimeMs() = 0L
    }
    val panel = PhotoFrameCalendarPanel(PrefsPortal().context, views, clock,
        settings = { ScreensaverConfig.Settings(calendarUrl = "https://example.test/calendar.ics", calendarRange = range) },
        testSource = { false }, featureOwnsScreen = { split != null }, splitPanel = { split })
    set(panel, "panel", Mockito.mock(LinearLayout::class.java))
    set(panel, "header", Mockito.mock(TextView::class.java))
    set(panel, "rows", Mockito.mock(LinearLayout::class.java))
    panel.agenda = agenda
    Mockito.mockStatic(DateFormat::class.java).use { formats ->
      // Without a pattern the headings worked only after another test had left one in DateFormatter's cache.
      formats.`when`<String> { DateFormat.getBestDateTimePattern(Mockito.any(), Mockito.anyString()) }.thenReturn("EEE, MMM d")
      panel.render()
    }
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
