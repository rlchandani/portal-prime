/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.ReminderFixtures.NOW
import com.immortal.launcher.ReminderFixtures.arjun
import com.immortal.launcher.ReminderFixtures.bins
import com.immortal.launcher.ReminderFixtures.clinic
import com.immortal.launcher.ReminderFixtures.leela
import com.immortal.launcher.ReminderFixtures.maya
import com.immortal.launcher.ReminderFixtures.people
import com.immortal.launcher.ReminderFixtures.reminder
import com.immortal.launcher.ReminderFixtures.state
import com.immortal.launcher.ReminderFixtures.zone
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who sees which reminder, when one is due, and how it announces itself. */
class ReminderPolicyTest {
  private val hour = 3_600_000L

  // ---- visibility ----

  private val alone = WhosThereUi(WhosThereIndicator.Hidden, WhosThereView.Personal(maya.id, othersNear = false), people, hidePrivate = false)
  private val joined = alone.copy(view = WhosThereView.Personal(maya.id, othersNear = true), hidePrivate = true)
  private val inDoubt = alone.copy(view = WhosThereView.Personal(maya.id, othersNear = false, confirm = true), hidePrivate = true)
  private val inCall = alone.copy(hidePrivate = true, inCall = true)

  private val kidsMode = alone.copy(hidePrivate = true, kids = true)

  private fun sheet(r: Reminder?, ui: WhosThereUi = alone) = ReminderVisibility.OpenSheet.over(r, ui)

  private fun ReminderVisibility.OpenSheet.then(ui: WhosThereUi, s: ReminderState = state) = under(ui, s, maya)

  private fun ReminderVisibility.OpenSheet.covered(ui: WhosThereUi, s: ReminderState = state, draftPrivate: Boolean = true) =
      requireNotNull(then(ui, s)).covered(ui, s, maya, draftPrivate)

  private fun stateWith(r: Reminder) = ReminderState(state.reminders + (r.id to r))

  @Test fun aSheetThatMayBePrivateIsCoveredExactlyWhilePrivateItemsHide() {
    listOf(sheet(null), sheet(clinic)).forEach { open ->
      assertFalse(open.covered(alone))
      assertFalse("others may see private items here", open.covered(joined.copy(hidePrivate = false)))
      listOf(joined, inDoubt, inCall, kidsMode).forEach { assertTrue("$it", open.covered(it)) }
    }
    listOf(ReminderFixtures.milk, bins).forEach { r ->
      assertFalse("not private", sheet(r).covered(joined, draftPrivate = false))
    }
  }

  @Test fun thePrivateSwitchInTheFormCountsAndSoDoesWhatIsSaved() {
    assertTrue("switched to private", sheet(bins).covered(joined, draftPrivate = true))
    assertTrue("switched off, not saved yet", sheet(clinic).covered(joined, draftPrivate = false))
    assertTrue("a new one, switched off", sheet(null).covered(joined, draftPrivate = false))
    assertTrue("made private on another Portal", sheet(ReminderFixtures.milk)
        .covered(joined, stateWith(ReminderFixtures.milk.copy(private = true)), draftPrivate = false))
  }

  @Test fun aSheetOpenedWhilePrivateItemsWereHiddenIsUsableUntilTheyHaveShownOnce() {
    listOf(joined, inDoubt, inCall, kidsMode).forEach { ui ->
      assertFalse("nothing new", sheet(null, ui).covered(ui))
      val shown = requireNotNull(sheet(null, ui).then(ui.copy(hidePrivate = false)))
      assertTrue("$ui", shown.covered(ui))
    }
  }

  @Test fun aNewReasonToHideCoversItAllTheSame() {
    assertTrue("in doubt, then others near", sheet(null, inDoubt).covered(joined))
    assertTrue("beside others, then in doubt", sheet(null, joined).covered(inDoubt))
    assertTrue("beside others, then a call", sheet(null, joined).covered(joined.copy(inCall = true)))
    assertTrue("beside others, then Kids mode", sheet(null, joined).covered(joined.copy(kids = true)))
    val left = requireNotNull(sheet(null, joined.copy(inCall = true)).then(inCall))
    assertFalse("they left", left.covered(inCall))
    assertTrue("someone came again", left.covered(joined.copy(inCall = true)))
    val covered = requireNotNull(sheet(null, inDoubt).then(joined))
    assertTrue("and it stays covered", covered.covered(joined))
  }

  @Test fun aKidsSheetIsNeverCovered() {
    val home = WhosThereUi(WhosThereIndicator.Hidden, WhosThereView.Personal(leela.id, othersNear = false), people)
    val near = home.copy(view = WhosThereView.Personal(leela.id, othersNear = true))
    val open = requireNotNull(sheet(null, home).under(near, state, leela))
    assertFalse(open.covered(near, state, leela, draftPrivate = false))
  }

  @Test fun anEditSheetFollowsItsReminderNotTheVisibleRows() {
    val earlier = (1..ReminderVisibility.HOME_ROWS).map { reminder("rearly000$it", "Earlier $it", maya, due = NOW + it) }
    val crowded = ReminderState(state.reminders + earlier.associateBy { it.id })
    assertTrue(ReminderVisibility.homeCard(crowded, maya, people, false).rows.none { it.reminder.id == clinic.id })
    assertEquals("pushed off the card", sheet(clinic), sheet(clinic).then(alone, crowded))
    listOf(alone, joined).forEach { ui ->
      assertNull("done", sheet(clinic).then(ui, stateWith(clinic.copy(done = true))))
      assertNull("deleted", sheet(clinic).then(ui, stateWith(clinic.copy(deleted = true))))
      assertNull("someone else's now",
          sheet(clinic).then(ui, stateWith(clinic.copy(person = arjun.id, personName = arjun.name))))
    }
  }

  @Test fun aReminderBelongsByIdOrByNameWhenThisPortalDoesntKnowTheId() {
    assertTrue(ReminderVisibility.belongsTo(clinic, maya, people))
    assertFalse(ReminderVisibility.belongsTo(clinic, arjun, people))
    val fromOtherPortal = clinic.copy(person = "otherportal1", personName = "maya")
    assertTrue(ReminderVisibility.belongsTo(fromOtherPortal, maya, people))
    // A known id never falls back to the name.
    val arjunsIdMayasName = clinic.copy(person = arjun.id, personName = "Maya")
    assertFalse(ReminderVisibility.belongsTo(arjunsIdMayasName, maya, people))
    assertFalse(ReminderVisibility.belongsTo(bins, maya, people))
    assertNull(ReminderVisibility.ownerOf(bins, people))
    assertEquals("Home", ReminderVisibility.ownerLabel(bins, people))
    assertEquals("Maya", ReminderVisibility.ownerLabel(fromOtherPortal, people))
  }

  @Test fun mayasHomeShowsHerRemindersThenTheHouseholdsAndBlursOnlyPrivateOnesWhenOthersNear() {
    val alone = ReminderVisibility.homeCard(state, maya, people, hidePrivate = false)
    assertEquals(listOf("rclinic01", "rgift0001", "rmilk0001", "rbins0001"), alone.rows.map { it.reminder.id })
    assertTrue(alone.rows.none { it.redacted })
    assertTrue(alone.hasPrivate)
    assertEquals(4, alone.total)
    val near = ReminderVisibility.homeCard(state, maya, people, hidePrivate = true)
    assertEquals(listOf(true, true, false, false), near.rows.map { it.redacted })
    assertEquals(2, near.privateHidden)
    assertTrue(near.rows.none { it.reminder.id == "rbill0001" }) // Arjun's never shows on Maya's Home
  }

  @Test fun doneRemindersLeaveTheHomeAndTheCardIsCapped() {
    val s = ReminderState(state.reminders + (clinic.id to clinic.copy(done = true)))
    assertTrue(ReminderVisibility.homeCard(s, maya, people, false).rows.none { it.reminder.id == clinic.id })
    val many = ReminderState((1..9).associate { "rmany$it" to reminder("rmany$it", "x$it", maya) })
    assertEquals(ReminderVisibility.HOME_ROWS, ReminderVisibility.homeCard(many, maya, people, false).rows.size)
  }

  @Test fun aKidsReminderIsNeverPrivateEvenIfAPeerSaysSo() {
    val s = ReminderState(mapOf("rkid00001" to reminder("rkid00001", "Swim", leela, private = true)))
    val card = ReminderVisibility.homeCard(s, leela, people, hidePrivate = true)
    assertFalse(card.rows.single().redacted)
    assertFalse(card.hasPrivate)
    assertFalse(ReminderVisibility.defaultPrivate(leela))
    assertTrue(ReminderVisibility.defaultPrivate(maya))
    assertFalse(ReminderVisibility.defaultPrivate(null))
  }

  @Test fun sharedSurfacesNeverCarryAPrivateReminderOnlyCounts() {
    val shared = ReminderVisibility.shared(state, people)
    assertTrue(shared.reminders.none { it.private })
    assertEquals(setOf("rmilk0001", "rbins0001", "rswim0001"), shared.reminders.map { it.id }.toSet())
    assertEquals(mapOf("Maya" to 2, "Arjun" to 1), shared.privateCounts)
  }

  @Test fun theBriefingGetsThePersonsOwnOpenRemindersSoonestFirst() {
    assertEquals(listOf("Call Dr. Rao's clinic", "Order Arjun's gift", "Pick up milk"),
        ReminderVisibility.briefingTitles(state, maya, people))
  }

  // ---- due ----

  @Test fun quietHoursAreAlwaysSilentAndAPersonsReminderChimesOnlyWhereTheyAre() {
    val d = ReminderDue::decide
    assertEquals(ReminderDue.Decision(sound = true, showTitle = true), d(bins, false, false, true))
    assertEquals(ReminderDue.Decision(sound = false, showTitle = true), d(bins, true, false, true))
    assertEquals(ReminderDue.Decision(sound = false, showTitle = false), d(clinic, false, false, true))
    assertEquals(ReminderDue.Decision(sound = true, showTitle = false), d(clinic, false, true, true))
    assertEquals(ReminderDue.Decision(sound = true, showTitle = true), d(clinic, false, true, false))
    assertEquals(ReminderDue.Decision(sound = false, showTitle = true), d(clinic, true, true, false))
    val milk = ReminderFixtures.milk
    assertEquals(ReminderDue.Decision(sound = false, showTitle = true), d(milk, false, false, true))
  }

  @Test fun dueNowSkipsAnnouncedFutureDoneAndLongMissedOnes() {
    val due = clinic.copy(dueMs = NOW - 1_000)
    val late = ReminderFixtures.gift.copy(dueMs = NOW - ReminderDue.LATE_LIMIT_MS - 1)
    val done = ReminderFixtures.milk.copy(dueMs = NOW - 1_000, done = true)
    val future = bins
    val s = ReminderState(listOf(due, late, done, future).associateBy { it.id })
    assertEquals(listOf(due.id), ReminderDue.dueNow(s, NOW, emptySet()).map { it.id })
    assertTrue(ReminderDue.dueNow(s, NOW, setOf(ReminderDue.key(due))).isEmpty())
    // Rescheduling makes a new due moment.
    assertTrue(ReminderDue.key(due) != ReminderDue.key(due.copy(dueMs = NOW + 5)))
    assertEquals(bins.dueMs, ReminderDue.nextDue(s, NOW))
    assertNull(ReminderDue.nextDue(ReminderState(), NOW))
  }

  @Test fun tagsReadLikeTheMock() {
    fun tag(due: Long?, use24: Boolean = false) = ReminderDue.tag(due, NOW, zone, use24, Locale.UK)
    assertNull(tag(null))
    assertEquals("6 pm", tag(NOW + 8 * hour))
    assertEquals("18:00", tag(NOW + 8 * hour, use24 = true))
    assertEquals("6:30 pm", tag(NOW + 8 * hour + 30 * 60_000))
    assertEquals("Tomorrow", tag(NOW + 24 * hour))
    assertEquals("3 days", tag(NOW + 72 * hour))
    assertEquals("22 Jan", tag(NOW + 7 * 24 * hour))
    assertEquals("Overdue", tag(NOW - 24 * hour))
    assertEquals("12 am", ReminderDue.clock(NOW + 14 * hour, zone, false, Locale.UK))
    assertEquals("12 pm", ReminderDue.clock(NOW + 2 * hour, zone, false, Locale.UK))
  }

  // ---- what the screens say ----

  private fun screen(due: Long?, now: Long = NOW, use24: Boolean = false, done: Boolean = false, zone: TimeZone = ReminderFixtures.zone) =
      ReminderDue.screenTag(reminder("rscreen01", "Bins out", due = due, done = done), now, zone, use24, Locale.UK)

  @Test fun screensSayOverdueAsSoonAsTheTimeHasPassed() {
    val minute = 60_000L
    for (use24 in listOf(false, true)) {
      assertEquals("Overdue", screen(NOW - minute, use24 = use24))
      assertEquals("Overdue", screen(NOW - 1, use24 = use24))
      assertEquals("Overdue", screen(NOW - hour, use24 = use24)) // 9 this morning
      assertEquals("Overdue", screen(NOW - 24 * hour, use24 = use24))
      assertNull(screen(null, use24 = use24))
    }
    assertEquals("10 am", screen(NOW))
    assertEquals("10:00", screen(NOW, use24 = true))
    assertEquals("6:30 pm", screen(NOW + 8 * hour + 30 * minute))
    assertEquals("18:30", screen(NOW + 8 * hour + 30 * minute, use24 = true))
    assertEquals("Tomorrow", screen(NOW + 24 * hour))
    assertEquals("3 days", screen(NOW + 72 * hour))
    assertEquals("22 Jan", screen(NOW + 7 * 24 * hour))
  }

  @Test fun theListAgreesWithTheToolsCardAboutWhatIsOverdue() {
    for (due in listOf(NOW - 1, NOW, NOW + 1)) {
      val card = ToolsSummaryText.reminders(listOf(due), NOW).contains("overdue")
      assertEquals("due $due", card, screen(due) == "Overdue")
    }
  }

  @Test fun aReminderMovesOnAtMidnight() {
    val midnight = ReminderDue.at(2027, 1, 16, 0, 0, zone)!!
    assertEquals("Tomorrow", screen(midnight, now = midnight - 1))
    assertEquals("12 am", screen(midnight, now = midnight))
    assertEquals("0:00", screen(midnight, now = midnight, use24 = true))
    assertEquals("Overdue", screen(midnight, now = midnight + 1))
    assertEquals("Overdue", screen(midnight - 60_000, now = midnight))
    assertEquals("9 am", screen(midnight + 9 * hour, now = midnight))
  }

  @Test fun clockAndZoneChangesNeverHideOrInventAnOverdueOne() {
    // The night the clocks go forward: 3 am is one and a half hours after 0:30.
    val spring = ReminderDue.at(2027, 3, 28, 3, 0, zone)!!
    val halfPast = ReminderDue.at(2027, 3, 28, 0, 30, zone)!!
    assertEquals(hour + 30 * 60_000, spring - halfPast)
    assertEquals("3 am", screen(spring, now = halfPast))
    assertEquals("Overdue", screen(spring, now = spring + 1))
    // The night they go back: due at the first 1:30, and it is now the second 1:10.
    val first = ReminderDue.at(2027, 10, 31, 0, 30, zone)!! + hour
    assertEquals("1:30 am", ReminderDue.clock(first, zone, false, Locale.UK))
    assertEquals("1:10 am", ReminderDue.clock(first + 40 * 60_000, zone, false, Locale.UK))
    assertEquals("Overdue", screen(first, now = first + 40 * 60_000))
    // Another zone changes the words, not what is overdue.
    val newYork = TimeZone.getTimeZone("America/New_York")
    assertEquals("12 pm", screen(NOW + 2 * hour))
    assertEquals("7 am", screen(NOW + 2 * hour, zone = newYork))
    assertEquals("Overdue", screen(NOW - 1, zone = newYork))
    // A clock set back again takes "Overdue" away.
    assertEquals("10 am", screen(NOW, now = NOW - hour))
  }

  @Test fun aDoneReminderIsNeverOverdue() {
    assertEquals("9 am", screen(NOW - hour, done = true))
    assertEquals("9:00", screen(NOW - hour, use24 = true, done = true))
    assertEquals("14 Jan", screen(NOW - 24 * hour, done = true))
    assertEquals("Tomorrow", screen(NOW + 24 * hour, done = true))
    assertNull(screen(null, done = true))
  }

  @Test fun homeKeepsItsHouseholdTagUntilTheReminderIsOverdue() {
    fun tag(due: Long?, mine: Boolean) = ReminderDue.homeTag(
        ReminderVisibility.Row(reminder("rhome0001", "Bins out", due = due), redacted = false, mine = mine), NOW, zone, false, Locale.UK)
    assertEquals("Home", tag(NOW + hour, mine = false))
    assertEquals("Home", tag(null, mine = false))
    assertEquals("Overdue", tag(NOW - 60_000, mine = false))
    assertEquals("11 am", tag(NOW + hour, mine = true))
    assertEquals("Overdue", tag(NOW - 60_000, mine = true))
    assertNull(tag(null, mine = true))
  }

  @Test fun theBannerGivesTheTimeWhileItIsThatMinuteThenOverdue() {
    fun banner(due: Long?, use24: Boolean = false) =
        ReminderDue.bannerTime(reminder("rbanner01", "Bins out", due = due), NOW, zone, use24, Locale.UK)
    assertEquals("10 am", banner(NOW))
    assertEquals("9:59 am", banner(NOW - 59_999))
    assertEquals("9:59", banner(NOW - 59_999, use24 = true))
    assertEquals("Overdue", banner(NOW - 60_000))
    assertEquals("Overdue", banner(NOW - 5 * hour))
    assertEquals("11 am", banner(NOW + hour)) // the clock was set back while it shows
    assertNull(banner(null))
  }

  @Test fun theSheetNamesItsDefaultTimeInTheChosenClock() {
    assertEquals("9 am", ReminderDue.defaultTime(use24 = false))
    assertEquals("9:00", ReminderDue.defaultTime(use24 = true))
    for (use24 in listOf(false, true)) {
      assertEquals(ReminderTimeText.Clock(9, 0), ReminderTimeText.parse(ReminderDue.defaultTime(use24)))
      // What the sheet fills in for a saved time reads back as that time.
      val saved = ReminderDue.clock(NOW + 8 * hour + 30 * 60_000, zone, use24, Locale.UK)
      assertEquals(ReminderTimeText.Clock(18, 30), ReminderTimeText.parse(saved))
    }
  }

  @Test fun timesResolveToTheNextOccurrenceOrAPickedDay() {
    assertEquals(NOW + 8 * hour, ReminderDue.nextAt(18, 0, NOW, zone))
    assertEquals(NOW + 23 * hour, ReminderDue.nextAt(9, 0, NOW, zone)) // 9:00 already passed → tomorrow
    assertEquals(NOW + 8 * hour, ReminderDue.dueFrom(0, ReminderTimeText.Clock(18, 0), NOW, zone))
    assertNull(ReminderDue.dueFrom(0, ReminderTimeText.Clock(8, 0), NOW, zone)) // past today
    assertEquals(NOW + 23 * hour, ReminderDue.dueFrom(1, null, NOW, zone)) // tomorrow 9:00
    assertNull(ReminderDue.dueFrom(null, ReminderTimeText.Clock(8, 0), NOW, zone))
    assertEquals(1, ReminderDue.dayOffsetOf(NOW + 23 * hour, NOW, zone))
    assertEquals(30, ReminderDue.dayOffsetOf(NOW + 30 * 24 * hour, NOW, zone))
    assertEquals(-1, ReminderDue.dayOffsetOf(NOW - 24 * hour, NOW, zone))
    assertNull(ReminderDue.dayOffsetOf(null, NOW, zone))
    assertEquals(NOW + 8 * hour, ReminderDue.at(2027, 1, 15, 18, 0, zone))
    assertNull(ReminderDue.at(2027, 2, 30, 18, 0, zone))
    assertNull(ReminderDue.at(2027, 13, 1, 18, 0, zone))
    val days = ReminderDue.dayOptions(ReminderDue.dayOf(NOW, zone), Locale.UK)
    assertEquals(listOf("No time", "Today", "Tomorrow", "Sunday"), days.take(4).map { it.first })
    assertEquals(listOf(null, 0, 1, 2, 3, 4, 5, 6), days.map { it.second })
  }

  @Test fun aSheetLeftOpenPastMidnightSavesTheDayOnScreen() {
    // Opened Friday 15 January at 23:58, saved Saturday at 0:05.
    val opened = ReminderDue.dayOf(ReminderDue.at(2027, 1, 15, 23, 58, zone)!!, zone)
    val now = ReminderDue.at(2027, 1, 16, 0, 5, zone)!!
    val six = ReminderTimeText.Clock(18, 0)
    fun due(offset: Int?, clock: ReminderTimeText.Clock? = six) = ReminderDue.dueOn(opened, offset, clock, now, zone)
    assertNull("Today is Friday, which has passed", due(0))
    assertEquals(ReminderDue.at(2027, 1, 16, 18, 0, zone), due(1))
    assertEquals(ReminderDue.at(2027, 1, 16, 9, 0, zone), due(1, clock = null))
    assertNull("passed by the current time", due(1, ReminderTimeText.Clock(0, 5)))
    assertEquals(ReminderDue.at(2027, 1, 16, 0, 6, zone), due(1, ReminderTimeText.Clock(0, 6)))
    assertNull(due(null))
    // Every weekday name on screen is the weekday that is saved.
    val names = java.text.SimpleDateFormat("EEEE", Locale.UK).apply { timeZone = ReminderFixtures.zone }
    val weekdays = ReminderDue.dayOptions(opened, Locale.UK).drop(3)
    assertEquals(listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday"), weekdays.map { it.first })
    weekdays.forEach { (label, offset) -> assertEquals(label, names.format(java.util.Date(due(offset)!!))) }
  }

  @Test fun theSheetsDaySurvivesZoneAndClockChanges() {
    // Opened in London on Friday at 23:30, when it is Saturday in Tokyo; the zone changes while it is open.
    val at = ReminderDue.at(2027, 1, 15, 23, 30, zone)!!
    val opened = ReminderDue.dayOf(at, zone)
    val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
    val nine = ReminderTimeText.Clock(9, 0)
    assertEquals(ReminderDue.at(2027, 1, 16, 9, 0, tokyo), ReminderDue.dueOn(opened, 1, nine, at, tokyo))
    assertNull(ReminderDue.dueOn(opened, 0, nine, at, tokyo))
    // Over the night the clocks go forward, 9:00 is still 9:00.
    val march = ReminderDue.dayOf(ReminderDue.at(2027, 3, 27, 12, 0, zone)!!, zone)
    assertEquals(ReminderDue.at(2027, 3, 28, 9, 0, zone), ReminderDue.dueOn(march, 1, nine, at, zone))
  }

  @Test fun typedAndSpokenTimesParse() {
    fun p(t: String) = ReminderTimeText.parse(t)?.let { it.hour to it.minute }
    assertEquals(18 to 30, p("18:30"))
    assertEquals(18 to 30, p("6:30 pm"))
    assertEquals(18 to 0, p("6pm"))
    assertEquals(18 to 0, p(" 6 PM "))
    assertEquals(6 to 30, p("0630"))
    assertEquals(6 to 30, p("6.30"))
    assertEquals(0 to 15, p("12:15 am"))
    assertEquals(12 to 0, p("12 pm"))
    assertEquals(12 to 0, p("noon"))
    assertEquals(0 to 0, p("midnight"))
    assertEquals(6 to 0, p("6"))
    assertNull(p("25:00"))
    assertNull(p("13 pm"))
    assertNull(p("6:75"))
    assertNull(p("soon"))
    assertNull(ReminderTimeText.parse(null))
  }
}
