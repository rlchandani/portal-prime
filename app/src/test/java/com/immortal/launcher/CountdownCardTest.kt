/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** What the Countdown card on Home says, and how it fits its slot. */
class CountdownCardTest {
  private fun day(year: Int, month: Int, day: Int) = WallClockDay(LocalDate.of(year, month, day).toEpochDay(), "UTC")
  private fun event(label: String, month: Int, day: Int, year: Int = 0, emoji: String = "") =
      CountdownConfig.Event(label.hashCode().toLong(), label, emoji, month, day, year)
  private fun said(events: List<CountdownConfig.Event>, on: WallClockDay) = CountdownCard.lines(events, on).map { it.name to it.phrase }

  @Test fun theNearestComesFirstWithTheNextTwoBelow() {
    val ten = (1..10).map { event("E$it", 6, 15 + it) }.reversed()
    assertEquals(listOf("E1" to "tomorrow", "E2" to "in 2 days", "E3" to "in 3 days"), said(ten, day(2026, 6, 15)))
    assertEquals(listOf("E1" to "tomorrow"), said(listOf(event("E1", 6, 16)), day(2026, 6, 15)))
    assertEquals(emptyList<Pair<String, String>>(), said(emptyList(), day(2026, 6, 15)))
  }

  /** The card is the whole household's, like the calendar: a private one keeps its day, not its name or picture. */
  @Test fun aPrivateOneKeepsItsDayButNotItsName() {
    val events = listOf(event("Private: Scan", 6, 16, emoji = "🏥"), event("Ring #private", 6, 17, emoji = "💍"),
        event("Trip", 6, 18, emoji = "✈️"))
    assertEquals(listOf("Private" to "tomorrow", "Private" to "in 2 days", "✈️ Trip" to "in 3 days"), said(events, day(2026, 6, 15)))
    assertEquals("🎉 Our private party", CountdownCard.name(event("Our private party", 6, 16, emoji = "🎉")))
  }

  private fun inSleeps(events: List<CountdownConfig.Event>, on: WallClockDay) =
      CountdownCard.lines(events, on, sleeps = true).map { it.name to it.phrase }

  @Test fun inSleepsUpToThirtyDaysAndInTheUsualWordsBeyond() {
    val trip = listOf(event("Trip", 7, 31, 2026))
    for ((on, words) in listOf(day(2026, 7, 31) to "Today", day(2026, 7, 30) to "1 sleep to go", day(2026, 7, 29) to "2 sleeps to go",
        day(2026, 7, 1) to "30 sleeps to go", day(2026, 6, 30) to "in 31 days"))
      assertEquals(listOf("Trip" to words), inSleeps(trip, on))
    assertEquals("over", emptyList<Pair<String, String>>(), inSleeps(trip, day(2026, 8, 1)))
  }

  @Test fun theSmallLinesSayTheSleepsShortSoTheNameKeepsItsRoom() {
    val events = listOf(event("A", 6, 15), event("B", 6, 16), event("C", 6, 20))
    assertEquals(listOf("A" to "Today", "B" to "1 sleep", "C" to "5 sleeps"), inSleeps(events, day(2026, 6, 15)))
    assertEquals(listOf("B" to "1 sleep to go", "C" to "5 sleeps"), inSleeps(events.drop(1), day(2026, 6, 15)))
  }

  @Test fun aPrivateOneInSleepsStillKeepsItsNameToItself() {
    assertEquals(listOf("Private" to "5 sleeps to go"), inSleeps(listOf(event("Private: Scan", 6, 20, emoji = "🏥")), day(2026, 6, 15)))
  }

  @Test fun sleepsAreOffUntilSomebodyTurnsThemOn() {
    val context = PrefsPortal().context
    assertFalse(CountdownSleepsConfig.load(context).enabled)
    CountdownSleepsConfig.setEnabled(context, true)
    assertTrue(CountdownSleepsConfig.load(context).enabled)
    CountdownSleepsConfig.setEnabled(context, false)
    assertFalse(CountdownSleepsConfig.load(context).enabled)
  }

  @Test fun theWordsMoveOnWithTheDay() {
    val birthday = listOf(event("Birthday", 6, 16, emoji = "🎂"))
    assertEquals(listOf("🎂 Birthday" to "in 12 days"), said(birthday, day(2026, 6, 4)))
    assertEquals(listOf("🎂 Birthday" to "tomorrow"), said(birthday, day(2026, 6, 15)))
    assertEquals(listOf("🎂 Birthday" to "today"), said(birthday, day(2026, 6, 16)))
    assertEquals(listOf("🎂 Birthday" to "in 364 days"), said(birthday, day(2026, 6, 17)))
  }

  @Test fun aOneTimeDateThatIsOverIsLeftOut() {
    val trip = event("Trip", 6, 14, 2026)
    assertEquals(listOf("Trip" to "today"), said(listOf(trip), day(2026, 6, 14)))
    assertEquals(emptyList<Pair<String, String>>(), said(listOf(trip), day(2026, 6, 15)))
    assertEquals(listOf("Later" to "in 5 days"), said(listOf(trip, event("Later", 6, 20, 2026)), day(2026, 6, 15)))
  }

  @Test fun yearEndAndTheLeapDay() {
    assertEquals(listOf("New Year" to "tomorrow"), said(listOf(event("New Year", 1, 1)), day(2026, 12, 31)))
    val leap = listOf(event("Leap", 2, 29))
    assertEquals(listOf("Leap" to "in 365 days"), said(leap, day(2027, 3, 1)))
    assertEquals(listOf("Leap" to "today"), said(leap, day(2028, 2, 29)))
  }

  @Test fun aNightWithAClockChangeIsStillOneDay() {
    val zone = "America/New_York"
    fun at(time: LocalDateTime) =
        WallClockDay.of(time.atZone(ZoneId.of(zone)).toInstant().toEpochMilli(), TimeZone.getTimeZone(zone))
    val spring = listOf(event("Spring", 3, 9, 2026))
    assertEquals(listOf("Spring" to "in 2 days"), said(spring, at(LocalDateTime.of(2026, 3, 7, 23, 59))))
    assertEquals(listOf("Spring" to "tomorrow"), said(spring, at(LocalDateTime.of(2026, 3, 8, 0, 0))))
    val autumn = listOf(event("Autumn", 11, 2, 2026))
    assertEquals(listOf("Autumn" to "tomorrow"), said(autumn, at(LocalDateTime.of(2026, 11, 1, 23, 59))))
    assertEquals(listOf("Autumn" to "today"), said(autumn, at(LocalDateTime.of(2026, 11, 2, 0, 0))))
  }

  @Test fun aDamagedListShowsWhatCanStillBeRead() {
    fun saved(raw: String): List<CountdownConfig.Event> {
      val prefs = ScreensaverTestPrefs(mapOf("events" to raw))
      val context = Mockito.mock(Context::class.java)
      Mockito.`when`(context.getSharedPreferences("immortal_countdown", Context.MODE_PRIVATE)).thenReturn(prefs)
      return Mockito.mockStatic(Log::class.java).use { CountdownConfig.load(context) }
    }
    assertEquals(listOf("🎂 Birthday" to "tomorrow"),
        said(saved("""[7,{"id":1,"label":"Birthday","emoji":"🎂","month":6,"day":16,"year":0},"x"]"""), day(2026, 6, 15)))
    assertEquals(emptyList<Pair<String, String>>(), said(saved("not a list"), day(2026, 6, 15)))
  }

  @Test fun aNameIsOneTidyLineOfText() {
    assertEquals(listOf("🎂 Two lines", "Event"),
        CountdownCard.lines(listOf(event(" Two\nlines ", 6, 16, emoji = "🎂"), event("  ", 6, 17)), day(2026, 6, 15)).map { it.name })
  }

  @Test fun aSaveIsNoticedUntilTheCardLeaves() {
    val prefs = Mockito.mock(SharedPreferences::class.java)
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.getSharedPreferences("immortal_countdown", Context.MODE_PRIVATE)).thenReturn(prefs)
    var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    Mockito.doAnswer { call -> listener = call.getArgument(0); null }.`when`(prefs)
        .registerOnSharedPreferenceChangeListener(Mockito.any(SharedPreferences.OnSharedPreferenceChangeListener::class.java))
    var changes = 0
    val stop = CountdownConfig.observe(context) { changes++ }
    listener!!.onSharedPreferenceChanged(prefs, "events")
    assertEquals(1, changes)
    stop()
    listener!!.onSharedPreferenceChanged(prefs, "events")
    assertEquals(1, changes)
  }

  // The standard card is 456 x 400 dp; 396 x 286 is left under its heading.
  @Test fun theStandardCardHasRoomForAllThree() {
    val layout = CountdownCardLayout.of(396f, 286f, cardScale = 1f, fontScale = 1f, phrase = "in 12 days", waiting = 5)
    assertEquals(CountdownCardLayout(1f, CountdownCardLayout.PHRASE_SP, nameLines = 2, next = 2), layout)
    val large = CountdownCardLayout.of(396f, 286f, cardScale = 1f, fontScale = 1.3f, phrase = "in 12 days", waiting = 5)
    assertEquals("large text keeps the next two and gives up the second name line", 1 to 2, large.nameLines to large.next)
  }

  @Test fun aShortCardKeepsTheNearestWhole() {
    val short = CountdownCardLayout.of(396f, 60f, cardScale = 1f, fontScale = 1f, phrase = "today", waiting = 2)
    assertEquals(1 to 0, short.nameLines to short.next)
    assertEquals(60f, short.heightDp(1f), .01f)
  }

  @Test fun nothingIsListedThatIsNotThere() {
    assertEquals(0, CountdownCardLayout.of(396f, 700f, 1f, 1f, "today", waiting = 0).next)
    assertEquals(1, CountdownCardLayout.of(396f, 700f, 1f, 1f, "today", waiting = 1).next)
  }

  @Test fun theLowCardOfTheTurnedSmallPortalKeepsTheNearestWhole() {
    val scale = HomeWidgetScale.of(322f, 229f)
    val low = CountdownCardLayout.of(262f, 115f, scale, fontScale = 1f, phrase = "in 12 days", waiting = 2)
    assertEquals("not made smaller, one more below", scale to 1, low.scale to low.next)
    assertEquals(0, CountdownCardLayout.of(262f, 115f, scale, fontScale = 1.3f, phrase = "in 12 days", waiting = 2).next)
  }

  /** The half-height cards of the turned small Portal; before, nothing said that there were more. */
  @Test fun aLowCardSaysHowManyItLeavesOut() {
    fun leftOut(count: Int, font: Float, width: Float = 262f, height: Float = 115f, scale: Float = HomeWidgetScale.of(322f, 229f)): Int {
      val events = (1..count).map { event("E$it", 6, 15 + it) }
      val today = day(2026, 6, 15)
      val said = CountdownsSaid(CountdownCard.lines(events, today), CountdownCard.beyond(events, today))
      return said.leftOut(CountdownCardLayout.of(width, height, scale, font, said.lines.first().phrase, said.lines.size - 1).next)
    }
    assertEquals("only the nearest is shown", 2, leftOut(3, font = 1.3f))
    assertEquals("one below it", 1, leftOut(3, font = 1f))
    assertEquals("the ones after the third count too", 9, leftOut(10, font = 1.3f))
    assertEquals(0, leftOut(1, font = 1.3f))
    for (count in listOf(3, 10)) assertEquals("the standard card stays as it was", 0, leftOut(count, 1.3f, 396f, 286f, 1f))
    val over = listOf(event("Trip", 6, 14, 2026), event("E1", 6, 16))
    assertEquals("one that is over isn't counted", 0, CountdownCard.beyond(over, day(2026, 6, 15)))
  }

  @Test fun theEmptyCardAlwaysShowsItsWholeButton() {
    for ((width, height) in listOf(322f to 229f, 456f to 229f, 322f to 260f, 322f to 560f, 456f to 400f, 936f to 812f))
      for (font in listOf(1f, 1.15f, 1.3f)) {
        val inner = width - CountdownCardLayout.SHELL_WIDTH
        val under = height - CountdownCardLayout.SHELL_HEIGHT
        val sentence = CountdownEmptyLayout.sentence(inner, under, font)
        assertTrue("$width x $height, text $font: $sentence", CountdownEmptyLayout.needed(sentence, inner, font) <= under)
      }
  }

  @Test fun theEmptyCardSaysLessWhenItIsLow() {
    val (long, short) = CountdownEmptyLayout.SENTENCES
    assertEquals(long, CountdownEmptyLayout.sentence(396f, 286f, fontScale = 1f))
    assertEquals(long, CountdownEmptyLayout.sentence(396f, 286f, fontScale = 1.3f))
    assertEquals(short, CountdownEmptyLayout.sentence(396f, 115f, fontScale = 1f))
    assertNull(CountdownEmptyLayout.sentence(262f, 115f, fontScale = 1f))
    assertNull(CountdownEmptyLayout.sentence(262f, 115f, fontScale = 1.3f))
  }

  @Test fun aTapOpensTheCountdownsOnceReadEvenWhenThereAreNone() {
    val one = listOf(CountdownCardLine("Birthday", "today"))
    assertTrue(CountdownCard.opens(one, editing = false))
    assertTrue("the empty card too", CountdownCard.opens(emptyList(), editing = false))
    assertFalse("not read yet", CountdownCard.opens(null, editing = false))
    assertFalse("in Customize", CountdownCard.opens(one, editing = true))
  }

  /** Every slot, down to the turned small Portal's 322 dp column, with normal and enlarged text. */
  @Test fun nothingIsEverCutOff() {
    for ((width, height) in listOf(322f to 229f, 456f to 229f, 322f to 260f, 322f to 560f, 456f to 400f, 456f to 812f, 936f to 400f, 936f to 812f))
      for (font in listOf(1f, 1.15f, 1.3f)) for (waiting in 0..3) for (phrase in listOf("today", "in 12 days", "30 sleeps to go", "in 26000 days")) {
        val inner = width - 60f
        val under = height - 114f
        val layout = CountdownCardLayout.of(inner, under, HomeWidgetScale.of(width, height), font, phrase, waiting)
        val case = "$width x $height, text $font, $waiting waiting, $phrase: $layout"
        assertTrue(case, layout.heightDp(font) <= under + .01f)
        assertTrue(case, layout.phraseSp * font * phrase.length * .58f <= inner + .01f)
        assertTrue(case, layout.phraseSp > CountdownCardLayout.NAME_SP * layout.scale)
      }
  }
}
