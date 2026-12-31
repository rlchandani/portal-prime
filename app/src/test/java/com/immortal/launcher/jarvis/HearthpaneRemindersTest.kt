/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.Reminder
import com.immortal.launcher.ReminderDraft
import com.immortal.launcher.ReminderDue
import com.immortal.launcher.ReminderFixtures
import com.immortal.launcher.ReminderFixtures.NOW
import com.immortal.launcher.ReminderFixtures.arjun
import com.immortal.launcher.ReminderFixtures.clinic
import com.immortal.launcher.ReminderFixtures.leela
import com.immortal.launcher.ReminderFixtures.maya
import com.immortal.launcher.ReminderFixtures.people
import com.immortal.launcher.ReminderFixtures.reminder
import com.immortal.launcher.ReminderFixtures.state
import com.immortal.launcher.ReminderOps
import com.immortal.launcher.ReminderResult
import com.immortal.launcher.ReminderState
import com.immortal.launcher.WhosThereUi
import com.immortal.launcher.WhosThereView
import java.util.TimeZone
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `hearthpane.reminders`: "me" resolution, and no private title or id ever reaching Jarvis's model. */
class HearthpaneRemindersTest {
  private var ui = WhosThereUi(people = people)
  private var s: ReminderState = state
  private val added = mutableListOf<ReminderDraft>()
  private val completed = mutableListOf<String>()
  private val tool = HearthpaneReminders(
      who = { ui }, state = { s },
      add = { d -> added += d; ReminderOps.add(s, "rjarvis${added.size}", d, "Jarvis", "kitchen", NOW).also { if (it is ReminderResult.Ok) s = it.state } },
      setDone = { id -> completed += id; ReminderOps.setDone(s, id, true, "kitchen", NOW).also { if (it is ReminderResult.Ok) s = it.state } },
      now = { NOW }, zone = { ReminderFixtures.zone })

  private fun call(vararg kv: Pair<String, Any>) = tool.invoke(JSONObject().apply { kv.forEach { (k, v) -> put(k, v) } }.toString())
  private fun mayaAlone() { ui = WhosThereUi(view = WhosThereView.Personal(maya.id, othersNear = false), people = people, hidePrivate = false) }
  private fun mayaWithOthers() { ui = WhosThereUi(view = WhosThereView.Personal(maya.id, othersNear = true), people = people, hidePrivate = true) }

  @Test fun remindMeIsTheRecognisedPersonPrivateByDefault() {
    mayaAlone()
    val r = call("action" to "add", "title" to "call mom", "for" to "me", "time" to "18:00")
    assertTrue(r.toString(), r.getBoolean("ok"))
    val d = added.single()
    assertEquals(maya.id, d.person)
    assertTrue(d.private)
    assertEquals(NOW + 8 * 3_600_000, d.dueMs)
    assertTrue(r.getString("message"), r.getString("message").contains("for Maya at 6 pm today"))
  }

  @Test fun remindMeWithNobodyRecognisedAsksWhoItsFor() {
    val r = call("action" to "add", "title" to "call mom", "for" to "me")
    assertTrue(r.getBoolean("needs_person"))
    assertTrue(r.getString("message").startsWith("Who's this for?"))
    assertTrue(added.isEmpty())
    // An unconfirmed ("Is this you?") Home is not "me" either.
    ui = WhosThereUi(view = WhosThereView.Personal(maya.id, othersNear = false, confirm = true), people = people)
    assertTrue(call("action" to "add", "title" to "x", "for" to "me").getBoolean("needs_person"))
  }

  @Test fun noOneEnrolledOrNoForMeansTheHousehold() {
    ui = WhosThereUi()
    assertTrue(call("action" to "add", "title" to "bins", "for" to "me").getBoolean("ok"))
    assertNull(added.last().person)
    ui = WhosThereUi(people = people)
    assertTrue(call("action" to "add", "title" to "bins").getBoolean("ok"))
    assertNull(added.last().person)
    assertFalse(added.last().private)
  }

  @Test fun namedPeopleKidsAndUnknownNames() {
    assertTrue(call("action" to "add", "title" to "bill", "for" to "arjun", "private" to false).getBoolean("ok"))
    assertEquals(arjun.id, added.last().person)
    assertFalse(added.last().private)
    assertTrue(call("action" to "add", "title" to "swim bag", "for" to "Leela", "private" to true).getBoolean("ok"))
    assertEquals(leela.id, added.last().person)
    assertFalse("kids never private", added.last().private)
    val unknown = call("action" to "add", "title" to "x", "for" to "Zed")
    assertTrue(unknown.getBoolean("needs_person"))
  }

  @Test fun badArgumentsAreRefused() {
    assertTrue(tool.invoke("not json").has("error"))
    assertTrue(call("action" to "fly").has("error"))
    assertTrue(call("action" to "add").has("error"))
    assertTrue(call("action" to "add", "title" to "x", "time" to "teatime").has("error"))
    assertTrue(call("action" to "add", "title" to "x", "date" to "tomorrow").has("error"))
    assertTrue(call("action" to "add", "title" to "x", "date" to "2020-01-01", "time" to "10:00").has("error"))
    assertTrue(call("action" to "add", "title" to "x", "date" to "2027-02-30").has("error"))
    assertTrue(added.isEmpty())
    assertTrue(call("action" to "add", "title" to "x", "date" to "2027-01-16").getBoolean("ok"))
    assertEquals(NOW + 23 * 3_600_000, added.single().dueMs)
  }

  @Test fun listingNeverReturnsAPrivateTitleOrIdEvenToTheOwnerAlone() {
    mayaAlone()
    val r = call("action" to "list", "for" to "me")
    val text = r.toString()
    assertFalse(text.contains(clinic.title))
    assertFalse(text.contains(clinic.id))
    assertFalse(text.contains(ReminderFixtures.gift.title))
    assertTrue(text.contains("Pick up milk"))
    assertEquals(2, r.getInt("private_count"))
    val arjuns = call("action" to "list", "for" to "Arjun").toString()
    assertFalse(arjuns.contains(ReminderFixtures.bill.title))
    val household = call("action" to "list", "for" to "household")
    assertEquals("Bins out", household.getJSONArray("reminders").getJSONObject(0).getString("title"))
  }

  @Test fun completingAPrivateOneNeedsTheOwnerAloneAndNeverEchoesIt() {
    mayaWithOthers()
    assertFalse(call("action" to "complete", "title" to "clinic").getBoolean("ok"))
    assertTrue(completed.isEmpty())
    ui = WhosThereUi(view = WhosThereView.Personal(arjun.id, othersNear = false), people = people, hidePrivate = false)
    assertFalse("not Arjun's", call("action" to "complete", "title" to "Rao clinic").getBoolean("ok"))
    mayaAlone()
    val r = call("action" to "complete", "title" to "call the clinic")
    assertTrue(r.getBoolean("ok"))
    assertEquals(listOf(clinic.id), completed)
    assertFalse(r.toString().contains("Rao"))
  }

  @Test fun completingSharedOnesByWordsOrIdButNeverAPrivateId() {
    assertTrue(call("action" to "complete", "title" to "milk").getString("message").contains("Pick up milk"))
    assertTrue(call("action" to "complete", "id" to "rbins0001").getBoolean("ok"))
    mayaAlone()
    assertFalse(call("action" to "complete", "id" to clinic.id).getBoolean("ok"))
    assertTrue(call("action" to "complete").has("error"))
  }

  // ----- which one is meant

  private fun open(vararg r: Reminder) { s = ReminderState(r.associateBy { it.id }) }
  private fun done(title: String) = call("action" to "complete", "title" to title)
  private fun ids(r: JSONObject): List<String> = r.getJSONArray("reminders").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
  private fun asks(title: String): JSONObject {
    val before = s
    val finished = completed.size
    val r = done(title)
    assertTrue(r.toString(), r.getBoolean("needs_which"))
    assertFalse(r.getBoolean("ok"))
    assertEquals("nothing is ticked off", finished, completed.size)
    assertEquals(before, s)
    return r
  }

  private val dentist = reminder("rdentist1", "Call dentist")
  private val school = reminder("rschool01", "Call school")

  @Test fun twoEqualMatchesAskAndTheAnswerThenWorks() {
    open(dentist, school)
    for (said in listOf("call", "Done with the call")) {
      val r = asks(said)
      assertTrue(r.toString(), r.getString("message").contains("Call dentist and Call school"))
      assertEquals(listOf(dentist.id, school.id), ids(r))
    }
    assertEquals("Done: Call dentist.", done("Yes, the dentist").getString("message"))
    assertEquals(listOf(dentist.id), completed)
    assertTrue("only one is left", done("call").getBoolean("ok"))
    assertEquals(listOf(dentist.id, school.id), completed)
  }

  @Test fun theAnswerMayAlsoBeAnId() {
    open(dentist, school)
    val asked = ids(done("call"))
    assertTrue(call("action" to "complete", "id" to asked[1]).getBoolean("ok"))
    assertEquals(listOf(school.id), completed)
  }

  @Test fun theExactTitleWinsOverALongerOne() {
    open(reminder("rlonger01", "Call dentist about school"), dentist)
    assertTrue(done("call dentist!").getBoolean("ok"))
    assertEquals(listOf(dentist.id), completed)
    // Also when it has nothing but small words in it.
    open(reminder("rsmall001", "Up and at it"), school)
    assertTrue(done("up and at it").getBoolean("ok"))
    assertEquals("rsmall001", completed.last())
  }

  @Test fun theTitleWithMoreOfTheWordsIsTheBetterMatch() {
    open(reminder("rbill0002", "Pay bill"), reminder("rbill0003", "Pay electricity bill"))
    assertTrue(done("paying: pay the electricity bill").getBoolean("ok"))
    assertEquals(listOf("rbill0003"), completed)
  }

  @Test fun thePersonsOwnWinsOnlyWhenItIsTheOnlyOne() {
    mayaAlone()
    val own = reminder("rown00001", "Call garage", maya)
    open(school, own)
    assertTrue(done("call").getBoolean("ok"))
    assertEquals(listOf(own.id), completed)
    open(school, own, reminder("rown00002", "Call bank", maya))
    val r = asks("call")
    assertEquals("their own first", school.id, ids(r).last())
    // Nobody recognised: nobody's own.
    ui = WhosThereUi(people = people)
    open(school, own)
    asks("call")
  }

  @Test fun atMostThreeTitlesAreNamed() {
    open(dentist, school, reminder("rgarage01", "Call garage"), reminder("rbank0001", "Call bank"), reminder("rplumber1", "Call plumber"))
    val r = asks("call")
    assertEquals(3, ids(r).size)
    assertTrue(r.toString(), r.getString("message").contains("and 2 more"))
  }

  @Test fun theSameTitleTwiceIsToldApartByItsTimeOrPerson() {
    open(reminder("rpills001", "Take pills", due = NOW + 3_600_000), reminder("rpills002", "Take pills", due = NOW + 24 * 3_600_000),
        reminder("rpills003", "take pills"))
    val r = asks("take pills")
    assertTrue(r.toString(), r.getString("message").contains("Take pills (at 11 am today), Take pills (tomorrow at 10 am) and take pills (with no time)"))
    open(reminder("rpills001", "Take pills", arjun), reminder("rpills002", "Take pills", leela))
    val who = asks("pills")
    assertTrue(who.toString(), who.getString("message").contains("for Arjun"))
    assertTrue(who.toString(), who.getString("message").contains("for Leela"))
  }

  @Test fun aPrivateOneIsOfferedWithoutItsTitleOrId() {
    mayaAlone()
    open(clinic, reminder("rown00001", "Call garage", maya), school)
    val r = asks("call")
    assertTrue(r.toString(), r.getString("message").contains("a private one"))
    assertFalse(r.toString().contains("Rao"))
    assertFalse(r.toString().contains(clinic.id))
    val answer = done("the private one")
    assertTrue(answer.toString(), answer.getBoolean("ok"))
    assertFalse(answer.toString().contains("Rao"))
    assertEquals(listOf(clinic.id), completed)
  }

  @Test fun twoPrivateOnesAreOnlyCounted() {
    mayaAlone()
    open(clinic, reminder("rbank0001", "Call bank", maya, private = true))
    val r = asks("call")
    assertTrue(r.toString(), r.getString("message").contains("2 private ones"))
    assertEquals(emptyList<String>(), ids(r))
    for (secret in listOf("Rao", "bank", "Bank", clinic.id, "rbank0001")) assertFalse(secret, r.toString().contains(secret))
    asks("private")
    assertTrue(done("the private call to the bank").getBoolean("ok"))
    assertEquals(listOf("rbank0001"), completed)
  }

  @Test fun aPrivateOneIsNotEvenOfferedWhenOthersAreNear() {
    mayaWithOthers()
    open(clinic, dentist, school)
    val r = asks("call")
    assertFalse(r.toString().contains("private"))
    val named = done("the private one")
    assertFalse(named.getBoolean("ok"))
    assertFalse(named.has("needs_which"))
    assertTrue(completed.isEmpty())
  }

  @Test fun nothingLikeItIsStillNotFound() {
    open(dentist, school)
    for (said in listOf("water the plants", "the", "?!")) {
      val r = done(said)
      assertFalse(r.getBoolean("ok"))
      assertFalse(r.has("needs_which"))
    }
    assertTrue(completed.isEmpty())
  }

  @Test fun toolsDispatchReachesTheRemindersSeam() {
    val tools = HearthpaneTools({ null }, { _, _ -> }, reminders = { JSONObject().put("seen", it) })
    assertEquals("{}", tools.invoke(HearthpaneTools.REMINDERS, "{}").getString("seen"))
    val failing = HearthpaneTools({ null }, { _, _ -> }, reminders = { error("boom") })
    assertEquals("reminders failed", failing.invoke(HearthpaneTools.REMINDERS, "{}").getString("error"))
  }

  /** Regression (Family, 1.270): "tomorrow at 9" landed two days out when the model sent a UTC date. */
  @Test fun relativeDaysResolveOnThePortalsClock() {
    assertTrue(call("action" to "add", "title" to "a", "day" to "tomorrow", "time" to "09:00").getBoolean("ok"))
    assertEquals(NOW + 23 * 3_600_000, added.last().dueMs)
    assertTrue(call("action" to "add", "title" to "b", "day" to "Today", "time" to "18:00").getBoolean("ok"))
    assertEquals(NOW + 8 * 3_600_000, added.last().dueMs)
    // NOW is a Friday: "friday" is next week's, "sunday" is in two days (9:00 by default).
    assertTrue(call("action" to "add", "title" to "c", "day" to "friday", "time" to "10:30").getBoolean("ok"))
    assertEquals(NOW + 7 * 86_400_000L + 30 * 60_000, added.last().dueMs)
    assertTrue(call("action" to "add", "title" to "d", "day" to "sunday").getBoolean("ok"))
    assertEquals(NOW + 2 * 86_400_000L - 3_600_000, added.last().dueMs)
    // "day" wins over a conflicting date; a passed time today and junk are refused.
    assertTrue(call("action" to "add", "title" to "e", "day" to "tomorrow", "date" to "2027-01-17", "time" to "09:00").getBoolean("ok"))
    assertEquals(NOW + 23 * 3_600_000, added.last().dueMs)
    assertTrue(call("action" to "add", "title" to "f", "day" to "today", "time" to "08:00").has("error"))
    assertTrue(call("action" to "add", "title" to "g", "day" to "someday").has("error"))
  }

  /** How the only reminder's time is said at [at]; null when it has none. */
  private fun said(due: Long?, at: Long = NOW, zone: TimeZone = ReminderFixtures.zone, use24: Boolean = false): String? {
    val only = ReminderState(listOf(ReminderFixtures.bins.copy(dueMs = due)).associateBy { it.id })
    val tool = HearthpaneReminders(who = { ui }, state = { only }, add = { error("no") }, setDone = { error("no") },
        now = { at }, zone = { zone }, use24 = { use24 })
    val item = tool.invoke("""{"action":"list","for":"household"}""").getJSONArray("reminders").getJSONObject(0)
    return if (item.has("due")) item.getString("due") else null
  }

  private fun moment(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0, zone: TimeZone = ReminderFixtures.zone): Long =
      ReminderDue.at(year, month, day, hour, minute, zone)!!

  /** NOW is Friday 15 January 2027, 10:00. */
  @Test fun daysAreSaidAsPeopleSayThem() {
    val day = 24 * 3_600_000L
    for ((due, words) in listOf(
        NOW - 3_600_000 to "overdue since 9 am today",
        NOW - 1 to "overdue since 9:59 am today",
        NOW to "at 10 am today", // due this moment: not overdue on the card either
        NOW + 2 * 3_600_000 to "at 12 pm today",
        NOW + day to "tomorrow at 10 am",
        NOW + 2 * day to "on Sunday at 10 am",
        NOW + 3 * day to "on Monday at 10 am",
        NOW + 6 * day to "on Thursday at 10 am",
        NOW + 7 * day to "on 22 January at 10 am",
        NOW + 90 * 60_000 + 7 * day to "on 22 January at 11:30 am",
        NOW - day to "overdue since yesterday 10 am",
        NOW - 2 * day to "overdue since 13 January at 10 am",
    )) assertEquals(words, said(due))
    assertNull("no time set", said(null))
    assertEquals("on Sunday at 10:00", said(NOW + 2 * day, use24 = true))
    assertEquals("overdue since yesterday 10:00", said(NOW - day, use24 = true))
  }

  @Test fun jarvisCallsOverdueWhatTheCardDoes() {
    for (due in listOf(NOW - 26 * 3_600_000, NOW - 3_600_000, NOW - 1, NOW, NOW + 1, NOW + 26 * 3_600_000)) {
      val onCard = ReminderDue.isOverdue(ReminderFixtures.bins.copy(dueMs = due), NOW)
      assertEquals("$due", onCard, said(due)!!.startsWith("overdue"))
    }
  }

  @Test fun midnightDecidesTheDay() {
    val late = moment(2027, 1, 15, 23, 59)
    assertEquals("at 11:59 pm today", said(late, at = late))
    assertEquals("tomorrow at 12 am", said(late + 60_000, at = late))
    assertEquals("overdue since yesterday 11:59 pm", said(late, at = late + 60_000))
    assertEquals("on Thursday at 11:59 pm", said(moment(2027, 1, 21, 23, 59), at = moment(2027, 1, 15, 0)))
    assertEquals("on 22 January at 12 am", said(moment(2027, 1, 22, 0), at = late))
  }

  @Test fun theYearIsSaidOnlyWhenTheDayAloneIsNotEnough() {
    val eve = moment(2026, 12, 31, 18)
    assertEquals("tomorrow at 9 am", said(moment(2027, 1, 1, 9), at = eve))
    assertEquals("on Saturday at 9 am", said(moment(2027, 1, 2, 9), at = eve))
    assertEquals("on 7 January at 9 am", said(moment(2027, 1, 7, 9), at = eve))
    assertEquals("overdue since 30 December at 9 am", said(moment(2026, 12, 30, 9), at = moment(2027, 1, 2, 9)))
    assertEquals("on 31 December 2027 at 9 am", said(moment(2027, 12, 31, 9), at = eve))
  }

  @Test fun aClockChangeDoesNotMoveTheDay() {
    // London: 28 March 2027 has 23 hours, 31 October 2027 has 25.
    assertEquals("tomorrow at 12 am", said(moment(2027, 3, 29, 0), at = moment(2027, 3, 28, 0)))
    assertEquals("on Monday at 9 am", said(moment(2027, 3, 29, 9), at = moment(2027, 3, 27, 23, 30)))
    assertEquals("at 11:30 pm today", said(moment(2027, 10, 31, 23, 30), at = moment(2027, 10, 31, 0)))
    assertEquals("on Saturday at 9 am", said(moment(2027, 11, 6, 9), at = moment(2027, 10, 31, 0)))
  }

  @Test fun theDayIsThePortalsOwn() {
    val zone = TimeZone.getTimeZone("America/Los_Angeles") // 2 am on the same Friday
    assertEquals("at 11 pm today", said(moment(2027, 1, 15, 23, zone = zone), zone = zone))
    assertEquals("on Sunday at 9 am", said(moment(2027, 1, 17, 9, zone = zone), zone = zone))
  }

  @Test fun addingSaysTheDayToo() {
    val r = call("action" to "add", "title" to "bins", "day" to "sunday", "time" to "10:00")
    assertEquals("Added for the household on Sunday at 10 am: bins.", r.getString("message"))
  }

  @Test fun aLongListSaysHowManyMoreThereAre() {
    fun list(n: Int): JSONObject {
      s = ReminderState((1..n).map { reminder("rlist%04d".format(it), "Thing $it") }.associateBy { it.id })
      return call("action" to "list", "for" to "household")
    }
    val ten = list(10)
    assertEquals(10, ten.getInt("count"))
    assertEquals(10, ten.getJSONArray("reminders").length())
    assertFalse(ten.has("more") || ten.has("more_note"))
    for ((n, more) in listOf(11 to 1, 14 to 4)) {
      val r = list(n)
      assertEquals(n, r.getInt("count"))
      assertEquals(10, r.getJSONArray("reminders").length())
      assertEquals(more, r.getInt("more"))
      assertTrue(r.toString(), r.getString("more_note").contains("and $more more"))
    }
  }

  @Test fun privateOnesStayOutOfThatCount() {
    mayaAlone()
    val public = (1..11).map { reminder("rlist%04d".format(it), "Thing $it", maya) }
    s = ReminderState((public + clinic + ReminderFixtures.gift).associateBy { it.id })
    val r = call("action" to "list", "for" to "me")
    assertEquals(11, r.getInt("count"))
    assertEquals(1, r.getInt("more"))
    assertEquals(2, r.getInt("private_count"))
    assertFalse(r.toString().contains(clinic.title))
  }
}
