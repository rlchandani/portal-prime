/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.ReminderFixtures.NOW
import com.immortal.launcher.ReminderFixtures.clinic
import com.immortal.launcher.ReminderFixtures.maya
import com.immortal.launcher.ReminderFixtures.reminder
import com.immortal.launcher.ReminderFixtures.zone
import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.ReminderLaterSettings
import com.immortal.launcher.settings.SettingsPresentation
import com.immortal.launcher.settings.SettingsSyncCatalog
import com.immortal.launcher.settings.effectiveScope
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** "In 10 min" and "In an hour" on a due reminder: it comes back once, at that time, everywhere. */
class ReminderLaterTest {
  private val bins = reminder("rbins0001", "Bins out", due = NOW)

  private fun stateOf(vararg r: Reminder) = ReminderState(r.associateBy { it.id })

  private fun later(s: ReminderState, choice: ReminderLater = ReminderLater.TEN_MINUTES, from: Long = NOW, at: Long = NOW + MINUTE,
                    by: String = "kitchen", id: String = bins.id) = ReminderOps.later(s, id, from, choice.delayMs, by, at)

  private fun ReminderResult.ok() = this as ReminderResult.Ok

  @Test fun itMovesToThatLongAfterTheTapAndKeepsEverythingElse() {
    val private = reminder("rclinic02", "Call the clinic", maya, private = true, due = NOW, seq = 4L)
    for ((choice, minutes) in listOf(ReminderLater.TEN_MINUTES to 10, ReminderLater.AN_HOUR to 60)) {
      val moved = later(stateOf(private), choice, id = private.id, by = "office").ok().reminder
      assertEquals(private.copy(dueMs = NOW + MINUTE + minutes * MINUTE, seq = 5L, by = "office"), moved)
    }
    assertEquals(listOf("In 10 min", "In an hour"), ReminderLater.entries.map { it.label })
  }

  @Test fun aReminderWhoseOwnersNameIsMissingCanStillBePutOff() {
    val nameless = bins.copy(person = maya.id, personName = "")
    assertEquals(NOW + 11 * MINUTE, later(stateOf(nameless)).ok().reminder.dueMs)
  }

  @Test fun aSecondTapOrATapOnAnOldBannerChangesNothing() {
    val moved = later(stateOf(bins)).ok().state
    assertEquals(ReminderResult.Refused(ReminderOps.MOVED), later(moved, ReminderLater.AN_HOUR))
    assertEquals(ReminderResult.Refused(ReminderOps.MOVED), later(stateOf(bins.copy(done = true))))
    assertEquals(ReminderResult.Refused("unknown_reminder"), later(stateOf(bins.copy(deleted = true))))
    assertEquals(ReminderResult.Refused("unknown_reminder"), later(ReminderState()))
  }

  @Test fun aRefusedTapLeavesTheBannerUpAndSaysSoUntilOneWorks() {
    val s = stateOf(bins)
    val up = ReminderTurns().check(s, NOW)
    val refused = later(s, at = Long.MAX_VALUE / 2)
    assertEquals(ReminderResult.Refused("invalid_reminder"), refused)
    assertEquals(up, up.check(s, NOW + MINUTE))
    val banner = ReminderBannerState().answered(refused)
    assertTrue(banner.failed)
    assertTrue(banner.answered(ReminderResult.Refused("companion_storage_unavailable")).failed)
    assertFalse(banner.answered(later(s)).failed)
  }

  @Test fun aTapOnAReminderAlreadyMovedOrGoneIsNoFailure() {
    val moved = later(later(stateOf(bins)).ok().state)
    for (r in listOf(moved, later(ReminderState()))) assertFalse(ReminderBannerState().answered(r).failed)
  }

  @Test fun aTapCountsOnlyOnceTheBannerHasAppeared() {
    var now = NOW
    var taps = 0
    val pause = ReminderTapPause { now }
    for (ms in listOf(0L, 150L, ReminderTapPause.APPEAR_MS - 1L)) { now = NOW + ms; pause.tap { taps++ } }
    assertEquals("the second half of a double tap", 0, taps)
    now = NOW + ReminderTapPause.APPEAR_MS
    pause.tap { taps++ }
    now += 60 * MINUTE
    pause.tap { taps++ }
    assertEquals("and from then on every tap", 2, taps)
  }

  @Test fun itLeavesTheBannerAndIsAnnouncedOnceAtTheNewTime() {
    val before = ReminderTurns().check(stateOf(bins), NOW)
    val s = later(stateOf(bins)).ok().state
    val away = before.check(s, NOW + MINUTE)
    assertNull(away.shown)
    assertNull(away.check(s, NOW + 11 * MINUTE - 1).shown)
    val back = away.check(s, NOW + 11 * MINUTE)
    assertEquals(ReminderMoment(bins.id, NOW + 11 * MINUTE), back.shown?.moment)
    assertEquals(back, back.check(s, NOW + 12 * MINUTE))
    assertNull("nor after Dismiss", back.advance(s, NOW + 12 * MINUTE).check(s, NOW + 13 * MINUTE).shown)
  }

  @Test fun twoPortalsTappingAtOnceEndUpWithOneTimeAndOneAnnouncement() {
    val kitchen = later(stateOf(bins), ReminderLater.TEN_MINUTES, by = "kitchen").ok().state
    val office = later(stateOf(bins), ReminderLater.AN_HOUR, by = "office").ok().state
    val merged = ReminderMerge.merge(kitchen, office)
    assertEquals(merged, ReminderMerge.merge(office, kitchen))
    val due = merged.reminders.getValue(bins.id).dueMs!!
    for (own in listOf(kitchen, office)) {
      var turns = ReminderTurns().check(stateOf(bins), NOW).check(own, NOW + MINUTE)
      val shown = mutableListOf<ReminderMoment>()
      for (minute in 2L..70L) {
        val next = turns.check(merged, NOW + minute * MINUTE)
        next.shown?.takeIf { it != turns.shown }?.let { shown += it.moment }
        turns = next
      }
      assertEquals(listOf(ReminderMoment(bins.id, due)), shown)
    }
  }

  @Test fun doneInOneRoomBeatsLaterInAnotherWhicheverPortalItIs() {
    val start = stateOf(bins.copy(seq = 3L))
    for ((doer, waiter) in listOf("a" to "z", "z" to "a")) {
      val done = ReminderOps.setDone(start, bins.id, true, doer, NOW + MINUTE).ok().state
      val put = later(start, by = waiter).ok().state
      val edited = ReminderOps.edit(start, bins.id, ReminderDraft("Both bins", null, "", NOW, false), waiter, NOW).ok().state
      for (other in listOf(put, edited)) for (merged in listOf(ReminderMerge.merge(done, other), ReminderMerge.merge(other, done))) {
        assertTrue("$doer done, $waiter not", merged.reminders.getValue(bins.id).done)
        // All a Portal with an older version looks at first: the higher number.
        assertEquals(merged.reminders.getValue(bins.id).seq, maxOf(done.reminders.getValue(bins.id).seq, other.reminders.getValue(bins.id).seq))
        assertTrue(done.reminders.getValue(bins.id).seq > other.reminders.getValue(bins.id).seq)
      }
      val gone = ReminderOps.delete(start, bins.id, waiter, NOW + MINUTE).ok().state
      assertTrue("a deletion stays one", ReminderMerge.merge(done, gone).reminders.getValue(bins.id).deleted)
    }
  }

  /** Everything the others may do with the public copy before they hear of it, one after the other too. */
  @Test fun madePrivateItNeverComesBackPublicWhateverTheOthersDidMeanwhile() {
    val milk = ReminderFixtures.milk.copy(dueMs = NOW, seq = 3L)
    val start = stateOf(milk)
    val private = ReminderDraft(milk.title, maya.id, "Maya", NOW, private = true)
    fun tick(s: ReminderState, done: Boolean) = ReminderOps.setDone(s, milk.id, done, OTHER, NOW).ok().state
    fun gone(s: ReminderState) = ReminderOps.delete(s, milk.id, OTHER, NOW).ok().state
    val done = tick(start, true)
    val back = BroughtBack.reminders(start, gone(done), OTHER, NOW).state
    assertFalse("brought back", back.reminders.getValue(milk.id).deleted)
    val public = mapOf("done" to done, "done, undone" to tick(done, false), "deleted" to gone(start), "done, deleted" to gone(done),
        "deleted, brought back" to back, "and done again" to tick(tick(back, false), true),
        "moved" to later(start, by = OTHER, id = milk.id).ok().state)
    for (me in listOf("a", "z")) {
      val mine = ReminderOps.editChanged(start, milk, private, me, NOW).ok().state
      for ((what, theirs) in public) for (merged in listOf(ReminderMerge.merge(mine, theirs), ReminderMerge.merge(theirs, mine))) {
        val r = merged.reminders.getValue(milk.id)
        assertTrue("$what, by $me", r.private && !r.deleted)
      }
    }
  }

  @Test fun theOwnerCanStillShowFinishAndDeleteWhatIsPrivate() {
    val milk = ReminderFixtures.milk.copy(dueMs = NOW, seq = 3L)
    val start = stateOf(milk)
    val private = ReminderDraft(milk.title, maya.id, "Maya", NOW, private = true)
    val mine = ReminderOps.edit(start, milk.id, private, "a", NOW).ok().state
    val theirs = ReminderOps.setDone(start, milk.id, true, "z", NOW).ok().state
    for (next in listOf(ReminderOps.edit(mine, milk.id, private.copy(private = false), "a", NOW), ReminderOps.setDone(mine, milk.id, true, "a", NOW),
        ReminderOps.delete(mine, milk.id, "a", NOW)).map { it.ok() }) {
      for (older in listOf(mine, theirs)) assertEquals(next.reminder, ReminderMerge.merge(older, next.state).reminders.getValue(milk.id))
    }
    val renamed = ReminderOps.edit(mine, milk.id, private.copy(title = "Oat milk"), "a", NOW).ok().reminder
    assertEquals("still private: an edit like any other", mine.reminders.getValue(milk.id).seq + 1, renamed.seq)
  }

  @Test fun aDeletionWinsOverDoneAndItsUndo() {
    val start = stateOf(bins)
    val done = ReminderOps.setDone(start, bins.id, true, "z", NOW).ok().state
    val undone = ReminderOps.setDone(done, bins.id, false, "z", NOW).ok().state
    val gone = ReminderOps.delete(start, bins.id, "a", NOW).ok().state
    for (theirs in listOf(done, undone)) assertTrue(ReminderMerge.merge(theirs, gone).reminders.getValue(bins.id).deleted)
  }

  @Test fun tenMinutesFromJustBeforeMidnightIsTomorrow() {
    val at = ReminderDue.at(2027, 1, 15, 23, 55, zone)!!
    val moved = later(stateOf(bins.copy(dueMs = at)), from = at, at = at).ok().reminder
    assertEquals(ReminderDue.at(2027, 1, 16, 0, 5, zone), moved.dueMs)
  }

  @Test fun theNewMomentFollowsTheSameSoundRules() {
    val moved = later(stateOf(bins)).ok().reminder
    assertFalse("quiet hours", ReminderDue.decide(moved, quietHours = true, ownerHere = false, hidePrivate = true).sound)
    assertTrue(ReminderDue.decide(moved, quietHours = false, ownerHere = false, hidePrivate = true).sound)
  }

  @Test fun theButtonsNeedTheSwitchAndATitleThatMayShow() {
    assertEquals(ReminderLater.entries, ReminderLater.offered(on = true, showTitle = true))
    assertTrue(ReminderLater.offered(on = false, showTitle = true).isEmpty())
    val hidden = ReminderDue.decide(clinic, quietHours = false, ownerHere = false, hidePrivate = true).showTitle
    assertTrue(ReminderLater.offered(on = true, showTitle = hidden).isEmpty())
  }

  /** The banner is Compose, so that every button asks the guard, and that the refusal is shown, is read from its source. */
  @Test fun everyButtonOfTheBannerAsksTheGuard() {
    val banner = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        .resolve("com/immortal/launcher/ReminderAlertBanner.kt").readText()
    val buttons = Regex("""ApprovedHome(Pill|Text)Button\([^)]*\) \{\s*(\S+)""").findAll(banner).map { it.groupValues[2] }.toList()
    assertEquals(listOf("pause.tap", "pause.tap", "pause.tap"), buttons)
    assertTrue("a new one for every moment", "remember(a.moment) { ReminderTapPause(" in banner)
    assertEquals("Done and the later buttons", 2, banner.split("banner = banner.answered(result)").size - 1)
    assertTrue("if (banner.failed && showTitle) Text(" in banner)
  }

  // --- the switch ---

  @Test fun itIsOffUntilSomebodyTurnsItOn() {
    val context = PrefsPortal().context
    assertFalse(ReminderLaterConfig.load(context).enabled)
    assertEquals(setOf("enabled"), ReminderLaterSettings.domain.apply(context, JSONObject().put("enabled", true)))
    assertTrue(ReminderLaterConfig.load(context).enabled)
  }

  @Test fun theSwitchIsExperimentalOnThisPortalOnlyAndExplainsItself() {
    val spec = ReminderLaterSettings.domain.specs.single() as BoolSpec<*>
    assertSame(FeatureRegistry.REMINDER_LATER, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.REMINDER_LATER.stage)
    assertNull(FeatureRegistry.REMINDER_LATER.evidenceVersion)
    assertFalse(spec.effectiveScope.synced)
    assertTrue("reminderlater.enabled" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(SettingsPageIds.HOME, settingsControlHome("reminderlater.enabled"))
    assertEquals(spec.help, SettingsPresentation.conciseHelp("reminderlater", spec.key, spec.help))
    assertTrue("every Portal and the phone" in spec.help.orEmpty())
    assertTrue("the banner reads it on the main thread", ReminderLaterConfig.PREFS in StartupPrefsWarmup.FILES)
  }

  private companion object {
    const val MINUTE = 60_000L
    const val OTHER = "other"
  }
}
