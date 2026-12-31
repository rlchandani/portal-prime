/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.ReminderFixtures.NOW
import com.immortal.launcher.ReminderFixtures.arjun
import com.immortal.launcher.ReminderFixtures.leela
import com.immortal.launcher.ReminderFixtures.maya
import com.immortal.launcher.ReminderFixtures.people
import com.immortal.launcher.ReminderFixtures.reminder
import com.immortal.launcher.ReminderFixtures.zone
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the reminder sheet shows for a saved reminder, and what it hands over to be saved. NOW is Friday 15 January, 10:00. */
class ReminderSheetFormTest {
  private val uk = Locale.UK
  private val hour = 3_600_000L
  private val day = 24 * hour

  private fun saved(due: Long?) = reminder("rsheet001", "Bins out", maya, due = due)
  private fun open(r: Reminder?, now: Long = NOW, use24: Boolean = false) = ReminderSheetForm.open(r, null, now, zone, use24)
  private fun ReminderSheetForm.result(r: Reminder?, now: Long = NOW, tz: TimeZone = zone) = save(r, people, now, tz)
  private fun ReminderSheetForm.draft(r: Reminder?, now: Long = NOW, tz: TimeZone = zone): ReminderDraft =
      (result(r, now, tz) as ReminderSheetForm.Save.Ready).draft

  @Test fun changingOnlyTheTitleKeepsAnyDueTimeExactly() {
    val odd = 12_345L // seconds the sheet doesn't show
    for (due in listOf(null, NOW - 400 * day, NOW - day + odd, NOW - hour + odd, NOW + odd, NOW + 6 * day + odd,
        NOW + 7 * day + odd, NOW + 300 * day)) for (use24 in listOf(false, true)) {
      val r = saved(due)
      val draft = open(r, use24 = use24).copy(title = "Bins and glass").draft(r)
      assertEquals("$due", due, draft.dueMs)
      // Through the store's own edit: the same due moment, so it doesn't ring again, and an overdue one stays overdue.
      val next = (ReminderOps.edit(ReminderState(mapOf(r.id to r)), r.id, draft, "kitchen", NOW) as ReminderResult.Ok).reminder
      assertEquals("Bins and glass", next.title)
      assertEquals(ReminderDue.key(r), ReminderDue.key(next))
      assertEquals(ReminderDue.isOverdue(r, NOW), ReminderDue.isOverdue(next, NOW))
    }
  }

  @Test fun anUntouchedDueTimeSurvivesMidnightAndAZoneChange() {
    val r = saved(NOW + 9 * day)
    val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
    assertEquals(r.dueMs, open(r).copy(title = "x").draft(r, now = NOW + day, tz = tokyo).dueMs)
  }

  @Test fun theSheetShowsTheRealDay() {
    fun label(due: Long?) = open(saved(due)).dayLabel(uk)
    assertEquals("No time", label(null))
    assertEquals("Today", label(NOW - hour))
    assertEquals("Tomorrow", label(NOW + day))
    assertEquals("Thursday", label(NOW + 6 * day))
    assertEquals("22 Jan", label(NOW + 7 * day))
    assertEquals("14 Jan", label(NOW - day))
    assertEquals("10 am", open(saved(NOW + 7 * day)).openedTime)
    assertEquals("10:00", open(saved(NOW + 7 * day), use24 = true).openedTime)
    // The date is one extra choice, only when the usual ones don't have it.
    assertEquals(8, open(null).dayOptions(uk).size)
    assertEquals(8, open(saved(NOW + 6 * day)).dayOptions(uk).size)
    assertEquals("22 Jan" to 7, open(saved(NOW + 7 * day)).dayOptions(uk).last())
  }

  @Test fun onlyAPersonsChoiceChangesOrClearsIt() {
    val r = saved(NOW + 7 * day)
    val form = open(r)
    assertNull(form.withDay("No time", uk).draft(r).dueMs)
    assertEquals(NOW + day, form.withDay("Tomorrow", uk).draft(r).dueMs)
    assertEquals("another time on the same date", NOW + 7 * day + 8 * hour, form.copy(time = "6 pm").draft(r).dueMs)
    assertEquals("back to what it was", r.dueMs, form.withDay("No time", uk).withDay("22 Jan", uk).draft(r).dueMs)
    assertEquals(form, form.withDay("Someday", uk))
  }

  @Test fun aChangedTimeMustStillLieAhead() {
    val passed = ReminderSheetForm.Save.Problem("That time has passed. Pick a later time or another day.")
    val old = saved(NOW - day)
    assertEquals(passed, open(old).copy(time = "11 am").result(old))
    val morning = saved(NOW - hour)
    assertEquals(passed, open(morning).copy(time = "8 am").result(morning))
    assertEquals(NOW + 8 * hour, open(morning).copy(time = "6 pm").draft(morning).dueMs)
    assertEquals(ReminderSheetForm.Save.Problem("Type a time like 18:30 or 6:30 pm"), open(morning).copy(time = "soon").result(morning))
    assertEquals(ReminderSheetForm.Save.Problem("Say what to remember"), open(morning).copy(title = " ").result(morning))
  }

  @Test fun aNewReminderLeftOpenPastMidnightHandsOverTheDayOnScreen() {
    val opened = ReminderDue.at(2027, 1, 15, 23, 58, zone)!!
    val now = ReminderDue.at(2027, 1, 16, 0, 5, zone)!!
    val form = open(null, now = opened).copy(title = "Bins out", time = "18:00")
    assertEquals(ReminderDue.at(2027, 1, 16, 18, 0, zone), form.withDay("Tomorrow", uk).draft(null, now).dueMs)
    assertEquals(ReminderDue.at(2027, 1, 18, 18, 0, zone), form.withDay("Monday", uk).draft(null, now).dueMs)
    assertTrue(form.withDay("Today", uk).result(null, now) is ReminderSheetForm.Save.Problem)
  }

  // ----- any day, from the month

  private fun date(year: Int, month: Int, day: Int): Long = java.time.LocalDate.of(year, month, day).toEpochDay()
  private val friday = date(2027, 1, 15)
  private fun anyDay(r: Reminder? = null, now: Long = NOW) = open(r, now).copy(anyDay = true)

  @Test fun switchedOffTheChoicesAreWhatTheyWere() {
    for (due in listOf(null, NOW - day, NOW + day, NOW + 7 * day, NOW + 400 * day)) {
      val form = open(saved(due))
      assertFalse(form.anyDay)
      assertEquals(form.dayOptions(uk).map { it.first }, form.dayChoices(uk))
      assertEquals(ReminderDue.dayOptions(friday, uk, form.openedOffset), form.dayOptions(uk))
    }
    val portal = PrefsPortal()
    assertFalse(ReminderAnyDayConfig.load(portal.context).enabled)
    ReminderAnyDayConfig.setEnabled(portal.context, true)
    assertTrue(ReminderAnyDayConfig.load(portal.context).enabled)
  }

  @Test fun anotherDayIsTheLastChoiceAndChangesNothingItself() {
    val form = anyDay()
    assertEquals(open(null).dayChoices(uk) + "Another day…", form.dayChoices(uk))
    assertEquals(form, form.withDay(ReminderSheetForm.ANOTHER_DAY, uk))
  }

  @Test fun aPickedDayKeepsTitleOwnerAndTime() {
    val typed = anyDay().copy(title = "Dent", ownerId = arjun.id, private = true, time = "14:30")
    val form = typed.withPicked(date(2027, 2, 20), friday)
    assertEquals(typed.copy(dayOffset = 36), form)
    assertEquals("20 Feb", form.dayLabel(uk))
    assertEquals(date(2027, 2, 20), form.chosenDay)
    assertEquals(ReminderDue.at(2027, 2, 20, 14, 30, zone), form.draft(null).dueMs)
    assertEquals("9:00 without a time", ReminderDue.at(2027, 2, 20, 9, 0, zone), form.copy(time = "").draft(null).dueMs)
  }

  @Test fun aPickedDayCanBeChangedAgain() {
    val once = anyDay().withPicked(date(2027, 2, 20), friday)
    val twice = once.withPicked(date(2027, 3, 3), friday)
    assertEquals("3 Mar", twice.dayLabel(uk))
    assertFalse("the first one is gone", "20 Feb" in twice.dayChoices(uk))
    assertEquals("Tomorrow", twice.withPicked(friday + 1, friday).dayLabel(uk))
    assertNull(twice.withDay("No time", uk).dayOffset)
    assertEquals(once, once.withDay("20 Feb", uk))
  }

  @Test fun theSavedDayStaysAChoiceBesideThePickedOne() {
    val r = saved(NOW + 7 * day)
    val form = anyDay(r).withPicked(date(2027, 2, 20), friday)
    assertEquals(listOf("22 Jan", "20 Feb", "Another day…"), form.dayChoices(uk).takeLast(3))
    assertEquals("back to what it was", r.dueMs, form.withDay("22 Jan", uk).draft(r).dueMs)
    assertEquals("picked in the month, too", r.dueMs, form.withPicked(date(2027, 1, 22), friday).draft(r).dueMs)
  }

  @Test fun theSameDateInTwoYearsIsTwoChoices() {
    val r = saved(ReminderDue.at(2028, 1, 22, 10, 0, zone))
    val form = anyDay(r).withPicked(date(2027, 1, 22), friday)
    assertEquals(listOf("22 Jan 2028", "22 Jan"), form.dayChoices(uk).takeLast(3).take(2))
    assertEquals(r.dueMs, form.withDay("22 Jan 2028", uk).draft(r).dueMs)
    assertEquals(ReminderDue.at(2027, 1, 22, 10, 0, zone), form.withDay("22 Jan", uk).draft(r).dueMs)
  }

  @Test fun leapDayAndTheTurnOfTheYear() {
    val leap = anyDay().copy(title = "x").withPicked(date(2028, 2, 29), friday)
    assertEquals("29 Feb 2028", leap.dayLabel(uk))
    assertEquals(ReminderDue.at(2028, 2, 29, 9, 0, zone), leap.draft(null).dueMs)
    val eve = ReminderDue.at(2027, 12, 31, 12, 0, zone)!!
    val next = anyDay(now = eve).copy(title = "x").withPicked(date(2028, 1, 9), date(2027, 12, 31))
    assertEquals("9 Jan 2028", next.dayLabel(uk))
    assertEquals(ReminderDue.at(2028, 1, 9, 9, 0, zone), next.draft(null, eve).dueMs)
  }

  @Test fun onlyDaysFromTodayToTwoYearsOnCanBePicked() {
    val form = anyDay()
    assertEquals(form, form.withPicked(friday - 1, friday))
    assertEquals(form, form.withPicked(date(2029, 1, 16), friday))
    // The store takes the very last one, also late in the evening.
    val last = form.withPicked(date(2029, 1, 15), friday).copy(title = "x", time = "23:59")
    assertEquals(ReminderDue.at(2029, 1, 15, 23, 59, zone), last.draft(null, ReminderDue.at(2027, 1, 15, 0, 0, zone)!!).dueMs)
  }

  @Test fun afterMidnightThePickedDayIsNamedFromTheNewToday() {
    val late = ReminderDue.at(2027, 1, 15, 23, 58, zone)!!
    val now = ReminderDue.at(2027, 1, 16, 0, 5, zone)!!
    val r = saved(NOW + 7 * day)
    val form = anyDay(r, late)
    assertEquals("yesterday by now", form, form.withPicked(friday, friday + 1))
    val today = form.withPicked(friday + 1, friday + 1)
    assertEquals("Today", today.dayLabel(uk))
    assertEquals(ReminderDue.at(2027, 1, 16, 10, 0, zone), today.draft(r, now).dueMs)
    assertEquals("the saved day is still itself", r.dueMs, today.withPicked(date(2027, 1, 22), friday + 1).draft(r, now).dueMs)
  }

  /** The sheet can't be drawn here; this pins that a cover, which leaves the fields out, leaves the month out too. */
  @Test fun theMonthIsPartOfTheFieldsACoverTakesAway() {
    val sheet = source("ReminderEditSheet.kt")
    val page = sheet.indexOf("ReminderDayPage(")
    assertTrue(page in sheet.indexOf("private fun ReminderFields(")..sheet.indexOf("private fun PrivateRow("))
    assertEquals(page, sheet.lastIndexOf("ReminderDayPage("))
    assertTrue("if (covering != null) CoveredReminder(covering.why)\n    else ReminderFields(form," in sheet)
  }

  /** Enrolled on another Portal only. */
  private val nana = WhosTherePerson("nanaid000001", "Nana", WhosThereRole.ADULT, 4, 1L)

  @Test fun anUntouchedOwnerIsKeptExactlyWhereverTheyAreEnrolled() {
    val mayaElsewhere = maya.copy(id = "mayaid000009", name = "maya") // the same person, enrolled on another Portal too
    for (owner in listOf(null, maya, leela, nana, mayaElsewhere)) for (hidden in listOf(false, true)) {
      if (hidden && (owner == null || owner == leela)) continue // these never have private ones
      val r = reminder("rowner001", "Bins out", owner, private = hidden, due = NOW + hour)
      val draft = open(r).copy(title = "Bins and glass").draft(r)
      assertEquals(r.person, draft.person)
      assertEquals(r.personName, draft.personName)
      assertEquals("$owner", hidden, draft.private)
      val next = (ReminderOps.edit(ReminderState(mapOf(r.id to r)), r.id, draft, "kitchen", NOW) as ReminderResult.Ok).reminder
      assertEquals(r.copy(title = "Bins and glass", seq = r.seq + 1), next)
    }
  }

  @Test fun anOwnerWhoIsUnenrolledWhileTheSheetIsOpenIsKept() {
    val r = saved(NOW + hour)
    val saved = open(r).copy(title = "x").save(r, people - maya, NOW, zone) as ReminderSheetForm.Save.Ready
    assertEquals(maya.id, saved.draft.person)
    assertEquals("Maya", saved.draft.personName)
  }

  @Test fun theSheetNamesTheOwnerJustAsTheListDoes() {
    val unnamed = reminder("rowner002", "Bins out", nana).copy(personName = "")
    for (r in listOf(reminder("rowner001", "Bins out", nana), unnamed, saved(null))) {
      assertEquals(ReminderVisibility.ownerLabel(r, people), open(r).ownerLabel(r, people))
      assertTrue(open(r).ownerLabel(r, people) in open(r).ownerOptions(r, people))
    }
    assertEquals("Someone", open(unnamed).ownerLabel(unnamed, people))
    val household = reminder("rowner003", "Bins out")
    assertEquals("Home (everyone)", open(household).ownerLabel(household, people))
    assertEquals(listOf("Home (everyone)", "Maya", "Arjun", "Leela"), open(household).ownerOptions(household, people))
    assertEquals("Home (everyone)", open(null).ownerLabel(null, people))
    assertEquals("Maya", ReminderSheetForm.open(null, maya, NOW, zone, false).ownerLabel(null, people))
  }

  @Test fun onlyAPersonsChoiceChangesTheOwner() {
    val r = reminder("rowner001", "Bins out", nana)
    val form = open(r)
    assertEquals("picking the same one again changes nothing", form, form.withOwner("Nana", r, people))
    val home = form.withOwner("Home (everyone)", r, people)
    assertNull(home.draft(r).person)
    assertEquals("", home.draft(r).personName)
    assertFalse(home.draft(r).private)
    val his = form.withOwner("Arjun", r, people)
    assertEquals(arjun.id, his.draft(r).person)
    assertEquals("Arjun", his.draft(r).personName)
    assertTrue("private by default, as for a new one", his.draft(r).private)
    assertFalse(form.withOwner("Leela", r, people).draft(r).private)
    assertEquals("back to what it was", form, his.withOwner("Nana", r, people))
    assertEquals(form, home.withOwner("Nana", r, people))
  }

  @Test fun anOwnerSavedWithoutANameGetsTheEnrolledOneOrATrueMessage() {
    val known = saved(NOW + hour).copy(personName = "")
    assertEquals(maya.id, open(known).draft(known).person)
    assertEquals("Maya", open(known).draft(known).personName)
    val unknown = reminder("rowner002", "Bins out", nana).copy(personName = "")
    assertEquals(ReminderSheetForm.Save.Problem("This reminder’s owner has no name here. Pick who it’s for."), open(unknown).result(unknown))
    assertEquals(ReminderSheetForm.Save.Problem("Say what to remember"), open(unknown).copy(title = " ").result(unknown))
    assertEquals(arjun.id, open(unknown).withOwner("Arjun", unknown, people).draft(unknown).person)
  }

  @Test fun aDayTooFarAheadIsCalledThat() {
    val r = saved(NOW + 900 * day)
    assertEquals(r.dueMs, open(r).draft(r).dueMs) // untouched: kept
    assertEquals(ReminderSheetForm.Save.Problem("That day is too far ahead. Pick another day."), open(r).copy(time = "6 pm").result(r))
  }

  /**
   * The sheet closes when Home is recreated (its callers only remember that it is open), so a form saved with the
   * screen would be handed to whichever reminder is opened next, or to a new one.
   */
  @Test fun aFormNeverOutlivesItsSheetOrMovesToAnotherReminder() {
    val sheet = source("ReminderEditSheet.kt")
    assertTrue("key(existing?.id) { ReminderSheetContent(existing, forPerson, people, cover, onDismiss) }" in sheet)
    assertFalse("rememberSaveable" in sheet)
  }

  private fun saveOver(opened: Reminder, now: Reminder, change: (ReminderSheetForm) -> ReminderSheetForm): Reminder =
      (ReminderOps.editChanged(ReminderState(mapOf(now.id to now)), opened, change(open(opened)).draft(opened), "kitchen", NOW)
          as ReminderResult.Ok).reminder

  @Test fun aTitleSavedAfterTheReminderWasPutOffKeepsTheNewTime() {
    val r = saved(NOW - hour)
    val putOff = (ReminderOps.later(ReminderState(mapOf(r.id to r)), r.id, r.dueMs!!, 600_000L, "office", NOW)
        as ReminderResult.Ok).reminder
    assertEquals(putOff.copy(title = "Bins and glass", seq = putOff.seq + 1, by = "kitchen"),
        saveOver(r, putOff) { it.copy(title = "Bins and glass") })
    assertEquals("a time picked in the sheet wins", NOW + 8 * hour, saveOver(r, putOff) { it.copy(time = "6 pm") }.dueMs)
    assertNull("so does No time", saveOver(r, putOff) { it.withDay("No time", uk) }.dueMs)
  }

  @Test fun everythingElseChangedElsewhereStaysToo() {
    val r = saved(NOW + hour)
    val elsewhere = r.copy(title = "Both bins", person = arjun.id, personName = "Arjun", private = true, seq = 5L)
    assertEquals(elsewhere.copy(dueMs = NOW + 8 * hour, seq = 6L), saveOver(r, elsewhere) { it.copy(time = "6 pm") })
    assertTrue("still private", saveOver(r, r.copy(private = true)) { it.copy(title = "x") }.private)
    assertTrue("the switch was about Maya, not Arjun", saveOver(r.copy(private = true), elsewhere) { it.copy(private = false) }.private)
    assertFalse(saveOver(r.copy(private = true), r.copy(private = true)) { it.copy(private = false) }.private)
    val leelas = saveOver(r, elsewhere.copy(private = false)) { it.withOwner("Leela", r, people) }
    assertEquals(listOf("Both bins", leela.id, "Leela", false), listOf(leelas.title, leelas.person, leelas.personName, leelas.private))
  }

  @Test fun aTitleMadePrivateElsewhereIsNeverHandedToSomebodyElse() {
    val r = saved(NOW + hour)
    val secret = r.copy(title = "Maya's surprise", private = true, seq = 5L)
    fun save(opened: Reminder, now: Reminder, change: (ReminderSheetForm) -> ReminderSheetForm) = ReminderOps.editChanged(
        ReminderState(mapOf(now.id to now)), opened, change(open(opened)).draft(opened), "kitchen", NOW)
    val refused = ReminderResult.Refused(ReminderOps.MADE_PRIVATE)
    for (owner in listOf("Home (everyone)", "Leela", "Arjun")) {
      assertEquals(owner, refused, save(r, secret) { it.withOwner(owner, r, people) })
      assertEquals("$owner, renamed here", refused, save(r, secret) { it.withOwner(owner, r, people).copy(title = "x") })
    }
    // Private when it was opened too, but renamed since: the person here doesn't know the new title.
    val before = r.copy(private = true)
    assertEquals(refused, save(before, secret) { it.copy(private = false) })
    assertEquals(refused, save(before, secret) { it.withOwner("Leela", before, people) })
    // Nothing unseen: showing it is the person's own choice.
    assertTrue(save(before, before.copy(dueMs = NOW + day)) { it.withOwner("Leela", before, people) } is ReminderResult.Ok)
    assertTrue(save(before, secret) { it.copy(title = "Bins", private = false) } is ReminderResult.Ok)
    assertTrue("private now" in ReminderSheetForm.refusal(ReminderOps.MADE_PRIVATE))
    assertFalse("private" in ReminderSheetForm.refusal("failed"))
  }

  @Test fun savingAfterItWasDeletedElsewhereIsRefused() {
    val r = saved(NOW + hour)
    assertEquals(ReminderResult.Refused("unknown_reminder"), ReminderOps.editChanged(
        ReminderState(mapOf(r.id to r.copy(deleted = true))), r, open(r).draft(r), "kitchen", NOW))
  }

  /** The sheet itself can't be drawn here; this pins that it saves what the form hands over and nothing of its own. */
  @Test fun theSheetSavesTheFormsDraft() {
    val sheet = source("ReminderEditSheet.kt")
    assertTrue("form.save(existing, people, ReminderStore.clock(), TimeZone.getDefault())" in sheet)
    assertTrue("RemindersFeature.add(context, draft," in sheet)
    assertTrue("RemindersFeature.edit(context, existing, draft)" in sheet)
    assertFalse("ReminderDraft(" in sheet)
    assertFalse("ownerId" in sheet)
    assertFalse("ReminderDue.dueOn" in sheet)
  }

  private val notSaved = ReminderResult.Refused("companion_storage_unavailable")
  private val couldNotSave = "Couldn’t save that. Try again."

  @Test fun anExceptionIsARefusalAndAnAnswerIsPassedOn() {
    val logged = mutableListOf<String>()
    val thrown = ReminderSheetForm.attempt("done", { logged += it }) { throw IllegalStateException("Bins out") }
    assertEquals("the message may hold a title", ReminderResult.Refused("IllegalStateException"), thrown)
    assertEquals(couldNotSave, ReminderTick().tapped().answered(thrown).problem())
    assertEquals("Couldn’t delete that. Try again.", ReminderSheetForm.deleteProblem(thrown))
    assertEquals(notSaved, ReminderSheetForm.attempt("done", { logged += it }) { notSaved })
    val r = saved(null)
    val ok = ReminderOps.setDone(ReminderState(mapOf(r.id to r)), r.id, true, "kitchen", NOW)
    assertEquals(ok, ReminderSheetForm.attempt("done", { logged += it }) { ok })
    assertEquals(listOf("reminder not done: IllegalStateException", "reminder not done: companion_storage_unavailable"), logged)
  }

  @Test fun aRefusedTickComesBackSaysSoAndCanBeTriedAgain() {
    val tapped = ReminderTick().tapped()
    assertTrue(tapped.ticked)
    assertNull(tapped.problem())
    val back = tapped.answered(notSaved)
    assertFalse(back.ticked)
    assertEquals(couldNotSave, back.problem())
    assertEquals("a new try starts clean", tapped.copy(tries = 2), back.tapped())
  }

  @Test fun aSavedTickAndOneThatIsGoneSayNothing() {
    val r = saved(null)
    val tapped = ReminderTick().tapped()
    assertEquals(tapped, tapped.answered(ReminderOps.setDone(ReminderState(mapOf(r.id to r)), r.id, true, "kitchen", NOW)))
    assertEquals(tapped, tapped.answered(ReminderOps.setDone(ReminderState(), r.id, true, "kitchen", NOW)))
    // Tools keeps the row: the next answer takes the text away.
    assertNull(ReminderTick(failed = true).answered(ReminderResult.Ok(ReminderState(), r)).problem())
  }

  @Test fun aCoveredRowSaysItWithoutOfferingABoxItDoesNotHave() {
    assertEquals("Couldn’t save that.", ReminderTick(failed = true).problem(short = true))
    assertNull(ReminderTick().problem(short = true))
  }

  @Test fun deleteClosesTheSheetUnlessItWasRefused() {
    val r = saved(null)
    val s = ReminderState(mapOf(r.id to r))
    assertEquals("Couldn’t delete that. Try again.", ReminderSheetForm.deleteProblem(notSaved))
    assertNull(ReminderSheetForm.deleteProblem(ReminderOps.delete(s, r.id, "kitchen", NOW)))
    val gone = ReminderState(mapOf(r.id to r.copy(deleted = true)))
    assertNull("somebody else was first", ReminderSheetForm.deleteProblem(ReminderOps.delete(gone, r.id, "kitchen", NOW)))
  }

  /** The real timing of a row; [waits] holds every wait it began, to be ended by the test. */
  private class Tick {
    val waits = mutableListOf<Pair<Long, CompletableDeferred<Unit>>>()
    var key by mutableStateOf(false)
    lateinit var state: MutableState<ReminderTick>
    val said get() = state.value.problem()

    fun tap() { state.value = state.value.tapped() }
    fun answer(r: ReminderResult) { state.value = state.value.answered(r) }
    fun compose(test: suspend (suspend () -> Unit) -> Unit) = HomeComposition().run({
      state = rememberReminderTick(key) { ms -> CompletableDeferred<Unit>().also { waits += ms to it }.await() }
    }, test)
  }

  @Test fun theTextLeavesAfterTenSeconds() = with(Tick()) { compose { settle ->
    settle()
    assertTrue("nothing went wrong yet", waits.isEmpty())
    tap()
    answer(notSaved)
    settle()
    assertEquals(couldNotSave, said)
    assertEquals(listOf(10_000L), waits.map { it.first })
    waits.single().second.complete(Unit)
    settle()
    assertNull(said)
    assertFalse(state.value.ticked)
  } }

  @Test fun aRetryClearsTheTextAndItsFailureGetsItsOwnTenSeconds() = with(Tick()) { compose { settle ->
    settle()
    tap()
    answer(notSaved)
    settle()
    tap()
    assertNull("gone with the tap", said)
    // Refused again before anything was drawn.
    answer(notSaved)
    settle()
    assertEquals(2, waits.size)
    waits[0].second.complete(Unit)
    settle()
    assertEquals("the first wait no longer counts", couldNotSave, said)
    waits[1].second.complete(Unit)
    settle()
    assertNull(said)
  } }

  @Test fun theEndOfTheWaitNeverUndoesARetryJustTapped() = with(Tick()) { compose { settle ->
    settle()
    tap()
    answer(notSaved)
    settle()
    waits.single().second.complete(Unit)
    tap()
    settle()
    assertTrue(state.value.ticked)
    assertNull(said)
  } }

  @Test fun aRowThatChangedMeanwhileStartsClean() = with(Tick()) { compose { settle ->
    settle()
    tap()
    answer(notSaved)
    settle()
    key = true
    settle()
    assertEquals(ReminderTick(), state.value)
  } }

  @Test fun aTickThatFailsAfterTheListClosedIsStillSaidOnTheCard() {
    val ticks = ReminderTicks()
    val waits = mutableListOf<CompletableDeferred<Unit>>()
    var list by mutableStateOf(true)
    lateinit var card: MutableState<ReminderTick>
    lateinit var inList: MutableState<ReminderTick>
    val wait: suspend (Long) -> Unit = { CompletableDeferred<Unit>().also { d -> waits += d }.await() }
    HomeComposition().run({
      card = rememberReminderTick(ticks, "rbins0001", wait)
      if (list) inList = rememberReminderTick(ticks, "rbins0001", wait)
    }) { settle ->
      settle()
      inList.value = inList.value.tapped()
      list = false
      settle()
      assertTrue("the card shows the tick too", card.value.ticked)
      inList.value = inList.value.answered(notSaved)
      settle()
      assertFalse(card.value.ticked)
      assertEquals(couldNotSave, card.value.problem())
      waits.single().complete(Unit)
      settle()
      assertNull("and only for its time", card.value.problem())
    }
  }

  @Test fun theLastLineSaysThatOneWithoutARowFailed() {
    val ticks = ReminderTicks()
    val waits = mutableListOf<CompletableDeferred<Unit>>()
    var line: String? = null
    HomeComposition().run({
      line = unseenTickProblem(ticks, listOf("rbins0001", "rmilk0002")) { CompletableDeferred<Unit>().also { d -> waits += d }.await() }
    }) { settle ->
      settle()
      assertNull(line)
      ticks.of("rshown001").value = ReminderTick().tapped().answered(notSaved)
      settle()
      assertNull("that one has its own row", line)
      val tick = ticks.of("rmilk0002")
      tick.value = tick.value.tapped()
      settle()
      assertNull(line)
      tick.value = tick.value.answered(notSaved)
      settle()
      assertEquals("Couldn’t save that.", line)
      waits.single().complete(Unit)
      settle()
      assertNull("then it counts again", line)
    }
  }

  @Test fun aFailedTickStaysWithItsReminder() {
    val ticks = ReminderTicks()
    val r = saved(null)
    ticks.of(r.id).value = ReminderTick().tapped().answered(notSaved)
    ticks.keepOpen(ReminderState(mapOf(r.id to r)))
    assertEquals(couldNotSave, ticks.of(r.id).value.problem())
    assertNull("no other row says it", ticks.of("rother001").value.problem())
  }

  @Test fun oneThatIsOpenedAgainHasAnEmptyBox() {
    val r = saved(null)
    for (over in listOf(mapOf(r.id to r.copy(done = true)), mapOf(r.id to r.copy(deleted = true)), emptyMap())) {
      val ticks = ReminderTicks()
      ticks.of(r.id).value = ReminderTick().tapped()
      ticks.keepOpen(ReminderState(over))
      assertEquals(ReminderTick(), ticks.of(r.id).value)
    }
  }

  /** The sheet can't be drawn here either: what went wrong stands in its fixed footer, before the fields that scroll. */
  @Test fun theSheetSaysWhatWentWrongBesideItsButtons() {
    val sheet = source("ReminderEditSheet.kt")
    val said = sheet.indexOf("EverydayError(error)")
    assertTrue(said in sheet.indexOf("actions = {")..sheet.indexOf("ToolsButton(\"Delete\""))
    assertEquals("only once", said, sheet.lastIndexOf("EverydayError(error)"))
  }

  /** The screens can't be drawn here; this pins that each of them uses the answer. */
  @Test fun everyDoneAndDeleteUsesItsAnswer() {
    for (name in listOf("RemindersHomeCard.kt", "ToolsReminders.kt")) {
      val screen = source(name)
      assertTrue(name, "tick = tick.tapped()" in screen)
      assertTrue(name, "tick = tick.answered(result)" in screen)
      assertTrue(name, "var tick by rememberReminderTick(" in screen)
      assertTrue(name, "tick.problem(" in screen)
      assertFalse(name, "runCatching" in screen)
    }
    assertTrue("if (problem == null) onDismiss() else error = problem" in source("ReminderEditSheet.kt"))
  }

  private fun source(name: String): String {
    val path = "src/main/java/com/immortal/launcher/$name"
    return listOf(File(path), File("app/$path")).first { it.isFile }.readText()
  }

  @Test fun aChosenDayBringsItsTimeIntoSight() {
    val form = anyDay()
    val picked = form.withPicked(date(2027, 2, 20), friday)
    assertTrue("from the month", form.asksForTime(picked))
    assertTrue("from the choices", form.asksForTime(form.withDay("Tomorrow", uk)))
    assertTrue("another one", picked.asksForTime(picked.withPicked(date(2027, 3, 3), friday)))
    assertFalse("the same one", picked.asksForTime(picked.withPicked(date(2027, 2, 20), friday)))
    assertFalse("No time has no field", picked.asksForTime(picked.withDay("No time", uk)))
    assertFalse("switched off, the sheet stays where it is", open(null).asksForTime(open(null).withDay("Tomorrow", uk)))
    val sheet = source("ReminderEditSheet.kt")
    assertTrue("choose(form.withDay(it))" in sheet && "choose(form.withPicked(day, today))" in sheet)
    assertTrue("bringIntoViewRequester(timeInView)" in sheet)
  }
}
