/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.CalendarFeed
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `hearthpane.calendar`: the household calendar for a day, the week or the weekend, worked out on the Portal's clock. */
class HearthpaneCalendarTest {
  private val hour = 3_600_000L
  private val day = 24 * hour
  /** Tuesday 17 November 2026, 07:05 UTC. */
  private val now = 1_794_899_100_000L
  /** Tuesday 17 November 2026, 00:00 UTC. */
  private val midnight = now - 7 * hour - 5 * 60_000L
  private var feed: CalendarFeed.Result? = CalendarFeed.Result(emptyList())
  private var hidden = false
  private var use24 = false
  private var clock = now
  private var zone = "UTC"
  private var mine: HearthpaneCalendar.Mine? = null
  private val tool = HearthpaneCalendar(feed = { feed }, hidden = { hidden }, now = { clock },
      zone = { TimeZone.getTimeZone(zone) }, locale = { Locale.US }, use24 = { use24 }, mine = { mine })

  private fun event(start: Long, title: String, hours: Long = 1, allDay: Boolean = false, location: String? = null) =
      CalendarFeed.Event(start, start + hours * hour, title, allDay, location)

  private fun events(vararg e: CalendarFeed.Event) { feed = CalendarFeed.Result(e.toList()) }

  private fun call(vararg kv: Pair<String, Any>) = tool.invoke(JSONObject().apply { kv.forEach { (k, v) -> put(k, v) } }.toString())

  @Test fun todayIsTheDefaultAndListsWhatIsStillToComeAllDayFirst() {
    events(event(midnight + 6 * hour, "Gym"), event(midnight + 18 * hour, "Dinner with Sam"),
        event(midnight + 9 * hour, "Dentist", location = "Main St"), event(midnight, "Mum's birthday", hours = 24, allDay = true),
        event(midnight + day + 9 * hour, "Tomorrow thing"))
    val r = call()
    assertTrue(r.getBoolean("ok"))
    val titles = (0 until r.getJSONArray("events").length()).map { r.getJSONArray("events").getJSONObject(it).getString("title") }
    assertEquals(listOf("Mum's birthday", "Dentist", "Dinner with Sam"), titles)
    assertEquals("Main St", r.getJSONArray("events").getJSONObject(1).getString("location"))
    assertEquals("Today you have 3 things: Mum's birthday all day, Dentist at 9:00 AM and Dinner with Sam at 6:00 PM.",
        r.getString("message"))
  }

  @Test fun anEventUnderWayStillCounts() {
    events(event(now - hour, "Standup", hours = 2))
    assertEquals("Today you have 1 thing: Standup at 6:05 AM.", call("day" to "today").getString("message"))
  }

  private fun says(expected: String, vararg kv: Pair<String, Any>) = assertEquals(expected, call(*kv).getString("message"))

  @Test fun whatBeganYesterdaySaysSinceWhenAndUntilWhen() {
    events(event(midnight - 2 * hour, "Visit", hours = 16))
    says("Today you have 1 thing: Visit since yesterday 10:00 PM until 2:00 PM.")
    says("This week you have 1 thing: today, Visit since yesterday 10:00 PM until 2:00 PM.", "day" to "week")
    assertEquals("since yesterday 10:00 PM until 2:00 PM", call().getJSONArray("events").getJSONObject(0).getString("time"))
    use24 = true
    says("Today you have 1 thing: Visit since yesterday 22:00 until 14:00.")
  }

  @Test fun longerAgoIsAWeekdayAndThenADate() {
    events(event(midnight - 2 * day + 9 * hour, "Visit", hours = 96))
    says("Today you have 1 thing: Visit since Sunday.")
    events(event(midnight - 6 * day + 9 * hour, "Visit", hours = 240))
    says("Today you have 1 thing: Visit since Wednesday.")
    events(event(midnight - 7 * day + 9 * hour, "Visit", hours = 240))
    says("Today you have 1 thing: Visit since November 10.")
  }

  @Test fun anEndAtMidnightIsTheWholeDayAndNotTheNextOne() {
    events(event(midnight - 2 * hour, "Visit", hours = 26))
    says("Today you have 1 thing: Visit since yesterday 10:00 PM.")
    says("Nothing on the calendar tomorrow.", "day" to "tomorrow")
  }

  @Test fun askedForTomorrowItCountsFromToday() {
    events(event(midnight + 22 * hour, "Night shift", hours = 8))
    says("Today you have 1 thing: Night shift at 10:00 PM.")
    says("Tomorrow you have 1 thing: Night shift from today 10:00 PM until 6:00 AM.", "day" to "tomorrow")
    events(event(midnight - 2 * hour, "Visit", hours = 40))
    says("Tomorrow you have 1 thing: Visit since yesterday 10:00 PM until 2:00 PM.", "day" to "tomorrow")
    events(event(midnight + 3 * day + 20 * hour, "Camp", hours = 24))
    says("On Saturday you have 1 thing: Camp from Friday until 8:00 PM.", "day" to "saturday")
  }

  @Test fun allDayOverSeveralDaysKeepsItsWords() {
    events(event(midnight - 2 * day, "Holiday", hours = 5 * 24, allDay = true))
    says("Today you have 1 thing: Holiday all day since Sunday.")
    events(event(midnight - day, "Holiday", hours = 2 * 24, allDay = true))
    says("Today you have 1 thing: Holiday all day since yesterday.")
    says("Nothing on the calendar tomorrow.", "day" to "tomorrow")
  }

  @Test fun yesterdayIsTheHouseholdsAlsoWhenTheClocksChange() {
    events(event(now - 8 * hour, "Visit", hours = 12))
    says("Today you have 1 thing: Visit since yesterday 11:05 PM until 11:05 AM.")
    zone = "America/Los_Angeles" // still the 16th there
    says("Today you have 1 thing: Visit at 3:05 PM.")
    zone = "America/New_York"
    clock = midnight - 15 * day + hour // 1 November 2026, 8:00 PM, after the hour was put back
    events(event(clock - 23 * hour, "Visit", hours = 24))
    says("Today you have 1 thing: Visit since yesterday 10:00 PM until 9:00 PM.")
  }

  @Test fun aPrivateOneThatBeganYesterdayStaysPrivate() {
    events(event(midnight - 2 * hour, "Private: surprise", hours = 16, location = "Town hall"))
    val r = call()
    assertEquals("Today you have 1 thing: Private since yesterday 10:00 PM until 2:00 PM.", r.getString("message"))
    assertFalse(r.toString(), "surprise" in r.toString() || "Town hall" in r.toString())
  }

  @Test fun tomorrowAndAWeekdayAreResolvedOnThePortalsClock() {
    events(event(midnight + day + 9 * hour, "Dentist"), event(midnight + 3 * day + 16 * hour + 30 * 60_000L, "Soccer"))
    assertEquals("Tomorrow you have 1 thing: Dentist at 9:00 AM.", call("day" to "Tomorrow").getString("message"))
    assertEquals("On Friday you have 1 thing: Soccer at 4:30 PM.", call("day" to "friday").getString("message"))
    // Today's own weekday name is today, not next week.
    events(event(midnight + 20 * hour, "Book club"))
    assertEquals("Today you have 1 thing: Book club at 8:00 PM.", call("day" to "Tuesday").getString("message"))
  }

  @Test fun twentyFourHourClockIsHonoured() {
    use24 = true
    events(event(midnight + day + 18 * hour, "Dinner"))
    assertEquals("Tomorrow you have 1 thing: Dinner at 18:00.", call("day" to "tomorrow").getString("message"))
  }

  @Test fun anEmptyDaySaysSo() {
    events(event(midnight + 2 * day, "Later"))
    assertEquals("Nothing on the calendar tomorrow.", call("day" to "tomorrow").getString("message"))
    assertTrue(call("day" to "tomorrow").getBoolean("ok"))
  }

  @Test fun theWeekNamesEachEventsDayAndCapsTheCount() {
    events(event(midnight + 9 * hour, "Dentist"), event(midnight + day + 10 * hour, "Call"),
        event(midnight + 3 * day + 16 * hour, "Soccer"), event(midnight + 8 * day, "Next week"))
    val r = call("day" to "this week")
    assertEquals("This week you have 3 things: today, Dentist at 9:00 AM; tomorrow, Call at 10:00 AM; " +
        "Friday, Soccer at 4:00 PM.", r.getString("message"))
    assertEquals("Friday", r.getJSONArray("events").getJSONObject(2).getString("day"))

    events(*(0 until 12).map { event(midnight + 8 * hour + it * hour / 2, "Slot $it") }.toTypedArray())
    val many = call("day" to "today")
    assertEquals(HearthpaneCalendar.MAX_EVENTS, many.getJSONArray("events").length())
    assertEquals(12 - HearthpaneCalendar.MAX_EVENTS, many.getInt("more"))
    assertTrue(many.getString("message"), many.getString("message").endsWith("and 4 more."))
  }

  @Test fun theWeekendIsTheComingSaturdayAndSunday() {
    events(event(midnight + 3 * day + 9 * hour, "Friday thing"), event(midnight + 4 * day + 10 * hour, "Market"),
        event(midnight + 5 * day + 11 * hour, "Brunch"), event(midnight + 6 * day + 9 * hour, "Monday thing"))
    assertEquals("This weekend you have 2 things: Saturday, Market at 10:00 AM; Sunday, Brunch at 11:00 AM.",
        call("day" to "weekend").getString("message"))
  }

  @Test fun aDateWithinTheFeedsHorizonWorksAndOthersAreRefused() {
    events(event(midnight + 27 * day + 12 * hour, "Party"))
    assertEquals("On Monday, December 14 you have 1 thing: Party at 12:00 PM.",
        call("date" to "2026-12-14").getString("message"))
    assertTrue(call("date" to "2026-11-01").getString("message").contains("only look ahead"))
    assertTrue(call("date" to "2027-06-01").getString("message").contains("45 days"))
    assertTrue(call("date" to "next tuesday-ish").has("error"))
    assertTrue(call("day" to "someday").has("error"))
  }

  @Test fun noCalendarGuestsAndAnUnreachableFeedEachSaySo() {
    feed = null
    assertFalse(call().getBoolean("ok"))
    assertTrue(call().getString("message").contains("No calendar"))

    feed = CalendarFeed.Result(listOf(event(midnight + 9 * hour, "Secret")))
    hidden = true
    val guest = call()
    assertFalse(guest.getBoolean("ok"))
    assertFalse(guest.toString().contains("Secret"))

    hidden = false
    feed = CalendarFeed.Result(emptyList(), unavailable = true)
    assertTrue(call().getString("message").contains("couldn't reach"))
  }

  @Test fun badArgumentsAndAFailingFeedAreErrorsNotCrashes() {
    assertTrue(tool.invoke("not json").has("error"))
    assertTrue(tool.invoke(null).getBoolean("ok"))
    val failing = HearthpaneCalendar(feed = { error("boom") }, hidden = { false }, now = { now },
        zone = { TimeZone.getTimeZone("UTC") }, locale = { Locale.US }, use24 = { false })
    assertEquals("calendar unavailable", failing.invoke("{}").getString("error"))
  }

  @Test fun titlesAreTrimmedToASpokenLength() {
    events(event(midnight + 9 * hour, "x".repeat(300)))
    val title = call().getJSONArray("events").getJSONObject(0).getString("title")
    assertEquals(HearthpaneCalendar.MAX_TITLE, title.length)
  }

  @Test fun nextIsTheSoonestEventStillToStartHoweverFarOut() {
    events(event(now - hour, "Standup", hours = 2), event(midnight, "Holiday", hours = 24, allDay = true),
        event(midnight + 12 * day + 15 * hour, "Dentist", location = "Main St"), event(midnight + 20 * day, "Later"))
    val r = call("day" to "next")
    assertTrue(r.getBoolean("ok"))
    assertEquals("Next on the calendar: Dentist on Sunday, November 29 at 3:00 PM.", r.getString("message"))
    assertEquals("Main St", r.getJSONArray("events").getJSONObject(0).getString("location"))
    events(event(midnight + day + 9 * hour, "Dentist"))
    assertEquals("Next on the calendar: Dentist tomorrow at 9:00 AM.", call("day" to "coming up").getString("message"))
    events()
    assertEquals("Nothing coming up on the calendar in the next 45 days.", call("day" to "next").getString("message"))
    feed = CalendarFeed.Result(emptyList(), unavailable = true)
    assertEquals("I couldn't reach the calendar just now.", call("day" to "next").getString("message"))
  }

  @Test fun myCalendarIsTheRecognisedPersonsUnlessTheHouseholdIsAsked() {
    events(event(midnight + 10 * hour, "Family brunch"))
    mine = HearthpaneCalendar.Mine("Maya", CalendarFeed.Result(listOf(event(midnight + 15 * hour, "Piano"))))
    val r = call("day" to "today")
    assertEquals("Maya", r.getString("whose"))
    assertEquals("Today you have 1 thing: Piano at 3:00 PM.", r.getString("message"))
    assertEquals("Next on the calendar: Piano today at 3:00 PM.", call("day" to "next", "for" to "me").getString("message"))
    val household = call("day" to "today", "for" to "household")
    assertFalse(household.has("whose"))
    assertEquals("Today you have 1 thing: Family brunch at 10:00 AM.", household.getString("message"))
  }

  @Test fun myCalendarWithNobodyRecognisedIsTheHouseholdsAndSaysSo() {
    events(event(midnight + 10 * hour, "Family brunch"))
    val r = call("for" to "me")
    assertEquals("I can't tell who's asking, so this is the household calendar.", r.getString("note"))
    assertTrue(r.getString("message").contains("Family brunch"))
    mine = HearthpaneCalendar.Mine("Maya", null)
    assertFalse(call("for" to "me").getBoolean("ok"))
  }

  @Test fun theHouseholdCalendarNeverGivesAPrivateTitleOrPlace() {
    events(event(midnight + 9 * hour, "Private: surprise", location = "Town hall"))
    fun check(expected: String, vararg args: Pair<String, Any>) {
      val r = call(*args)
      assertEquals(expected, r.getString("message"))
      assertEquals("Private", r.getJSONArray("events").getJSONObject(0).getString("title"))
      assertFalse(r.toString(), "surprise" in r.toString() || "Town hall" in r.toString())
    }
    check("Today you have 1 thing: Private at 9:00 AM.")
    check("This week you have 1 thing: today, Private at 9:00 AM.", "day" to "week")
    check("Next on the calendar: Private today at 9:00 AM.", "day" to "next")
    // Someone recognised who asks for the family's calendar still gets the shared one.
    mine = HearthpaneCalendar.Mine("Maya", CalendarFeed.Result(emptyList()))
    check("Today you have 1 thing: Private at 9:00 AM.", "for" to "household")
  }

  @Test fun privatePersonalEventsAreKeptBackWhileOthersMayHear() {
    val events = listOf(
        com.immortal.launcher.PersonalEvent(now, now + hour, "Therapy", false, "Clinic", com.immortal.launcher.EventOwner.MINE, private = true),
        com.immortal.launcher.PersonalEvent(now, now + hour, "Piano", false, null, com.immortal.launcher.EventOwner.MINE, private = false))
    val hidden = HearthpaneCalendar.personal(events, hidePrivate = true)
    assertEquals(listOf("Private", "Piano"), hidden.map { it.title })
    assertEquals(null, hidden[0].location)
    assertEquals(listOf("Therapy", "Piano"), HearthpaneCalendar.personal(events, hidePrivate = false).map { it.title })
  }
}
