/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import android.util.Log
import com.immortal.launcher.CountdownCard
import com.immortal.launcher.CountdownConfig
import com.immortal.launcher.GuestContent
import com.immortal.launcher.GuestMode
import com.immortal.launcher.GuestModeState
import com.immortal.launcher.GuestPolicy
import com.immortal.launcher.HomeWidgetStore
import com.immortal.launcher.PrefsPortal
import com.immortal.launcher.WallClockDay
import java.time.LocalDate
import java.util.Calendar
import java.util.GregorianCalendar
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mockStatic

/** `hearthpane.countdowns`: the saved countdowns by voice, with the card's days and the card's privacy. */
class HearthpaneCountdownsTest {
  private var events = listOf(event("Trip to Rome", 6, 27, 2026, "✈️"), event("Birthday", 6, 16, emoji = "🎂"),
      event("School play", 6, 18, 2026), event("Marathon", 9, 1, 2026), event("Concert", 6, 12, 2026))
  private var unreadable = 0
  private var readable = true
  private var guests = false
  private var today: Calendar = GregorianCalendar(2026, Calendar.JUNE, 15, 23, 59)
  private val tool = HearthpaneCountdowns(saved = { if (readable) CountdownConfig.Saved(events, unreadable) else null },
      hidden = { guests }, now = { today })

  private fun event(label: String, month: Int, day: Int, year: Int = 0, emoji: String = "") =
      CountdownConfig.Event(label.hashCode().toLong(), label, emoji, month, day, year)

  private fun call(name: String? = null) = tool.invoke(JSONObject().apply { name?.let { put("name", it) } }.toString())
  private fun said(name: String? = null) = call(name).getString("message")

  @Test fun withoutANameItSaysTheNextThreeAsTheCardDoes() {
    val r = call()
    assertTrue(r.getBoolean("ok"))
    assertEquals("The next countdowns: Birthday tomorrow, School play in 3 days and Trip to Rome in 12 days. " +
        "1 more after that.", r.getString("message"))
    val card = CountdownCard.lines(events, WallClockDay(LocalDate.of(2026, 6, 15).toEpochDay(), "UTC")).map { it.phrase }
    val spoken = r.getJSONArray("countdowns")
    assertEquals(card, (0 until spoken.length()).map { spoken.getJSONObject(it).getString("when") })
    for (vague in listOf("", "my countdowns", "the countdown")) assertEquals(r.toString(), call(vague).toString())
  }

  @Test fun oneByItsNameInTheUsersWords() {
    for (name in listOf("trip to Rome", "the trip", "our trip", "Rome", "TRIP"))
      assertEquals(name, "Trip to Rome is in 12 days.", said(name))
    assertEquals("Birthday is tomorrow.", said("my birthday"))
    assertEquals("Birthday is tomorrow.", said("Grandma's birthday"))
    assertEquals(12, call("trip").getJSONArray("countdowns").getJSONObject(0).getInt("days"))
  }

  @Test fun todayTomorrowAndOver() {
    assertEquals("Concert was 3 days ago.", said("concert"))
    today = GregorianCalendar(2026, Calendar.JUNE, 13, 0, 0)
    assertEquals("Concert was yesterday.", said("concert"))
    today = GregorianCalendar(2026, Calendar.JUNE, 16, 0, 0)
    assertEquals("Birthday is today.", said("birthday"))
    today = GregorianCalendar(2026, Calendar.JUNE, 17, 0, 0)
    assertEquals("a yearly one moves on", "Birthday is in 364 days.", said("birthday"))
  }

  @Test fun twoThatFitAreAskedAbout() {
    events = events + event("Trip to Oslo", 8, 1, 2026)
    val r = call("trip")
    assertFalse(r.getBoolean("ok"))
    assertTrue(r.getBoolean("needs_which"))
    assertEquals("Which one? Trip to Rome in 12 days and Trip to Oslo in 47 days. Ask the user.", r.getString("message"))
    assertEquals("Trip to Oslo is in 47 days.", said("Oslo"))
  }

  @Test fun theExactNameWinsAndSoDoesTheOneStillAhead() {
    events = listOf(event("Trip", 7, 1, 2026), event("Trip to Rome", 6, 27, 2026))
    assertEquals("Trip is in 16 days.", said("the trip"))
    events = listOf(event("Trip", 6, 1, 2026), event("Trip", 7, 1, 2026))
    assertEquals("Trip is in 16 days.", said("trip"))
  }

  @Test fun aPrivateOneGivesItsDayAndNeverItsName() {
    events = listOf(event("Private: Scan", 6, 16, emoji = "🏥"), event("Ring #private", 6, 17, emoji = "💍"), event("Trip", 6, 18))
    val all = call().toString()
    assertEquals("The next countdowns: A private one tomorrow, A private one in 2 days and Trip in 3 days.", said())
    for (secret in listOf("Scan", "Ring", "🏥", "💍")) assertFalse(secret, secret in all)
    // The right word must not sound different from a wrong one.
    assertEquals(call("zebra").toString(), call("scan").toString())
    assertEquals(call("zebra").toString(), call("private").toString())
    assertEquals("There's no saved countdown by that name. Saved: Trip. Private ones are not read out by name.", said("ring"))
  }

  @Test fun guestsHearNothing() {
    guests = true
    for (r in listOf(call(), call("trip"))) {
      assertFalse(r.getBoolean("ok"))
      assertEquals("The countdowns are hidden while guests are here.", r.getString("message"))
      assertFalse(r.has("countdowns"))
    }
  }

  @Test fun theCardAndTheAnswerHideTogether() {
    try {
      GuestMode.set(GuestModeState(active = true, untilMs = null))
      assertEquals(GuestMode.hides(GuestContent.CALENDAR), GuestPolicy.hidesHomeWidget(HomeWidgetStore.KIND_COUNTDOWN))
      assertTrue(GuestPolicy.hidesHomeWidget(HomeWidgetStore.KIND_COUNTDOWN))
    } finally {
      GuestMode.set(GuestModeState.OFF)
    }
  }

  @Test fun unreadableIsNotNone() {
    events = emptyList()
    assertEquals("No countdowns are saved on this Portal.", said())
    unreadable = 1
    assertFalse(call().getBoolean("ok"))
    assertEquals("I can't say: One saved countdown can't be read.", said("trip"))
    readable = false
    assertFalse(call().getBoolean("ok"))
    assertEquals("I couldn't read the saved countdowns.", said())
  }

  @Test fun onlyPastOnesAndNoneByThatName() {
    events = listOf(event("Concert", 6, 12, 2026))
    assertEquals("No saved countdown is still ahead.", said())
    unreadable = 2
    assertEquals("There's no saved countdown by that name. Saved: Concert. 2 saved countdowns can't be read.",
        said("holiday"))
  }

  @Test fun whatIsSavedTellsUnreadableFromEmptyAndUndated() {
    fun saved(raw: String?) = PrefsPortal().also { p -> raw?.let { p.prefs(CountdownConfig.PREFS).edit().putString("events", it).apply() } }
        .let { CountdownConfig.readSaved(it.context) }
    mockStatic(Log::class.java).use {
      assertNull(saved("not json"))
      assertEquals(0, saved(null)!!.dated.size + saved(null)!!.unreadable)
      val some = saved("""[{"id":1,"label":"No day","month":5},{"id":2,"label":"Leo","emoji":"L","month":1,"day":1}]""")!!
      assertEquals(listOf("Leo"), some.dated.map { it.label })
      assertEquals(1, some.unreadable)
      val damaged = saved("""["x",7,null]""")!!
      assertEquals(0, damaged.dated.size)
      assertEquals(3, damaged.unreadable)
      assertEquals("one of each", 2, saved("""["x",{"id":1,"label":"No day","month":5}]""")!!.unreadable)
    }
  }

  @Test fun badArguments() {
    assertTrue(tool.invoke("[").has("error"))
    assertTrue(tool.invoke(null).getBoolean("ok"))
    assertTrue(tool.invoke("""{"name":7}""").getBoolean("ok"))
  }
}
