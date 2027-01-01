/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When to glance, which Home to show, what stays private, and the indicator. */
class WhosTherePolicyTest {

  private val now = 1_000_000_000L
  private val go = GlanceInputs(
      trigger = GlanceTrigger.ARRIVAL, nowMs = now, enabled = true, enrolled = 2, modelsReady = true,
      cameraGranted = true, pausedUntilMs = 0L, quietHours = false, debugIgnoreQuiet = false, inCall = false,
      homeInFront = true, screenAwake = true, cameraBusy = false, lastGlanceEndMs = 0L, lastRecognisedMs = 0L)

  private fun skip(i: GlanceInputs) = (WhosThereGlancePolicy.decide(i) as? GlanceDecision.Skip)?.reason

  @Test fun anOperatorCheckShowsTheTestPersonBeforeAnyoneReal() {
    val test = WhosThereDebug.TEST_ID
    assertEquals(listOf(test, "a", "b"), WhosThereViewPolicy.simulated(listOf("a", "b", test)))
    assertEquals(listOf("a", "b"), WhosThereViewPolicy.simulated(listOf("a", "b")))
  }

  @Test fun allClearGlances() = assertEquals(GlanceDecision.Go, WhosThereGlancePolicy.decide(go))

  @Test fun everyPrivacyRuleBlocks() {
    assertEquals(GlanceSkip.OFF, skip(go.copy(enabled = false)))
    assertEquals(GlanceSkip.NOBODY_ENROLLED, skip(go.copy(enrolled = 0)))
    assertEquals(GlanceSkip.MODELS_UNAVAILABLE, skip(go.copy(modelsReady = false)))
    assertEquals(GlanceSkip.NO_PERMISSION, skip(go.copy(cameraGranted = false)))
    assertEquals(GlanceSkip.PAUSED, skip(go.copy(pausedUntilMs = now + 1)))
    assertEquals(GlanceSkip.QUIET_HOURS, skip(go.copy(quietHours = true)))
    assertEquals(GlanceSkip.IN_CALL, skip(go.copy(inCall = true)))
    assertEquals(GlanceSkip.NOT_FOREGROUND, skip(go.copy(homeInFront = false)))
    assertEquals(GlanceSkip.SCREEN_OFF, skip(go.copy(screenAwake = false)))
    assertEquals(GlanceSkip.BUSY, skip(go.copy(cameraBusy = true)))
  }

  @Test fun offWinsOverEverything() {
    assertEquals(GlanceSkip.OFF, skip(go.copy(enabled = false, inCall = true, quietHours = true, homeInFront = false)))
  }

  @Test fun quietHoursHaveAnOperatorOverrideButCallsDoNot() {
    assertNull(skip(go.copy(quietHours = true, debugIgnoreQuiet = true)))
    assertEquals(GlanceSkip.IN_CALL, skip(go.copy(quietHours = true, debugIgnoreQuiet = true, inCall = true)))
  }

  @Test fun pauseExpires() = assertNull(skip(go.copy(pausedUntilMs = now)))

  @Test fun cooldownBetweenGlances() {
    assertEquals(GlanceSkip.COOLDOWN, skip(go.copy(lastGlanceEndMs = now - 5_000)))
    assertNull(skip(go.copy(lastGlanceEndMs = now - WhosThereGlancePolicy.COOLDOWN_MS)))
    // A tap may look again sooner, but not in a tight loop.
    assertNull(skip(go.copy(trigger = GlanceTrigger.MANUAL, lastGlanceEndMs = now - 5_000)))
    assertEquals(GlanceSkip.COOLDOWN, skip(go.copy(trigger = GlanceTrigger.MANUAL, lastGlanceEndMs = now - 1_000)))
  }

  @Test fun aTapInsideItsCooldownLooksAgainWhenItEnds() {
    val tap = go.copy(trigger = GlanceTrigger.MANUAL, lastGlanceEndMs = now - 1_000)
    assertEquals(2_000L, WhosThereGlancePolicy.retryInMs(tap))
    assertNull("allowed now", WhosThereGlancePolicy.retryInMs(tap.copy(lastGlanceEndMs = now - 5_000)))
    assertNull("another rule refused it", WhosThereGlancePolicy.retryInMs(tap.copy(inCall = true)))
    assertNull("only taps", WhosThereGlancePolicy.retryInMs(go.copy(lastGlanceEndMs = now - 1_000)))
  }

  @Test fun aRefusedArrivalLeavesAWaitingTapAlone() {
    val refused = GlanceDecision.Skip(GlanceSkip.COOLDOWN)
    assertFalse(WhosThereGlancePolicy.replacesWaitingTap(GlanceTrigger.ARRIVAL, refused))
    assertFalse(WhosThereGlancePolicy.replacesWaitingTap(GlanceTrigger.WAKE, refused))
    assertTrue(WhosThereGlancePolicy.replacesWaitingTap(GlanceTrigger.ARRIVAL, GlanceDecision.Go))
    assertTrue(WhosThereGlancePolicy.replacesWaitingTap(GlanceTrigger.MANUAL, refused))
  }

  @Test fun notAgainRightAfterARecognition() {
    assertEquals(GlanceSkip.RECENTLY_RECOGNISED, skip(go.copy(lastRecognisedMs = now - 10_000)))
    assertEquals(GlanceSkip.RECENTLY_RECOGNISED, skip(go.copy(trigger = GlanceTrigger.WAKE, lastRecognisedMs = now - 10_000)))
    assertNull(skip(go.copy(trigger = GlanceTrigger.MANUAL, lastRecognisedMs = now - 10_000)))
    assertNull(skip(go.copy(lastRecognisedMs = now - WhosThereGlancePolicy.RECOGNISED_HOLD_MS)))
  }

  private fun ps(p: Presence, s: ScreenState, since: Long = 0L, confident: Boolean = true) = PresenceState(p, s, confident, since)

  @Test fun arrivalsTrigger() {
    val t = WhosThereGlancePolicy.trigger(ps(Presence.ABSENT, ScreenState.INTERACTIVE), ps(Presence.PRESENT, ScreenState.INTERACTIVE), now)
    assertEquals(GlanceTrigger.ARRIVAL, t)
  }

  @Test fun waking_into_home_with_someone_here_triggers() {
    assertEquals(GlanceTrigger.WAKE, WhosThereGlancePolicy.trigger(
        ps(Presence.PRESENT, ScreenState.DREAMING), ps(Presence.PRESENT, ScreenState.INTERACTIVE), now))
    assertEquals(GlanceTrigger.WAKE, WhosThereGlancePolicy.trigger(
        ps(Presence.PRESENT, ScreenState.OFF), ps(Presence.PRESENT, ScreenState.INTERACTIVE), now))
  }

  @Test fun nonArrivalsDoNot() {
    // Screen not awake: the camera can't open anyway.
    assertNull(WhosThereGlancePolicy.trigger(ps(Presence.ABSENT, ScreenState.DREAMING), ps(Presence.PRESENT, ScreenState.DREAMING), now))
    // Still present, still awake.
    assertNull(WhosThereGlancePolicy.trigger(ps(Presence.PRESENT, ScreenState.INTERACTIVE), ps(Presence.PRESENT, ScreenState.INTERACTIVE), now))
    // Leaving.
    assertNull(WhosThereGlancePolicy.trigger(ps(Presence.PRESENT, ScreenState.INTERACTIVE), ps(Presence.ABSENT, ScreenState.INTERACTIVE), now))
    // Unconfident presence counts as unknown; a short unknown is not an arrival.
    assertNull(WhosThereGlancePolicy.trigger(ps(Presence.ABSENT, ScreenState.INTERACTIVE, confident = false),
        ps(Presence.PRESENT, ScreenState.INTERACTIVE, confident = false), now))
    // Waking with nobody known to be here.
    assertNull(WhosThereGlancePolicy.trigger(ps(Presence.UNKNOWN, ScreenState.OFF, since = now - 1_000),
        ps(Presence.UNKNOWN, ScreenState.INTERACTIVE), now))
  }

  @Test fun returningToHomeAfterAWhileWithSomeoneHereIsAWake() {
    val here = ps(Presence.PRESENT, ScreenState.INTERACTIVE)
    assertEquals(GlanceTrigger.WAKE, WhosThereGlancePolicy.onReturn(WhosThereGlancePolicy.RETURN_AFTER_MS, here))
    assertNull(WhosThereGlancePolicy.onReturn(5_000, here)) // back from Settings: no glance
    assertNull(WhosThereGlancePolicy.onReturn(120_000, ps(Presence.ABSENT, ScreenState.INTERACTIVE)))
    assertNull(WhosThereGlancePolicy.onReturn(120_000, ps(Presence.PRESENT, ScreenState.INTERACTIVE, confident = false)))
  }

  @Test fun longUnknownThenPresentIsAnArrival() {
    assertEquals(GlanceTrigger.ARRIVAL, WhosThereGlancePolicy.trigger(
        ps(Presence.UNKNOWN, ScreenState.INTERACTIVE, since = now - 61_000), ps(Presence.PRESENT, ScreenState.INTERACTIVE), now))
  }

  // ---- view selection ----

  private val maya = WhosTherePerson("mayaaaaa", "Maya", WhosThereRole.ADULT, 0, 0L)
  private val arjun = WhosTherePerson("arjunnnn", "Arjun", WhosThereRole.ADULT, 1, 0L)
  private val leela = WhosTherePerson("leelaaaa", "Leela", WhosThereRole.KID, 3, 0L)
  private val people = listOf(maya, arjun, leela)

  private fun out(rec: List<String>, faces: Int = rec.size, unsure: String? = null) = GlanceOutcome(rec, unsure, faces, 5)

  private fun permitted(view: WhosThereView, enabled: Boolean = true, pausedUntil: Long = 0L, guests: Boolean = false,
      who: List<WhosTherePerson> = people) = WhosThereViewPolicy.permitted(view, who, enabled, pausedUntil, guests, now)

  @Test fun guestModeAPauseAndTheOffSwitchShowEveryoneTheSharedHome() {
    val views = listOf(WhosThereView.Personal("mayaaaaa", othersNear = false), WhosThereView.Personal("mayaaaaa", true, picked = true),
        WhosThereView.Personal("mayaaaaa", false, confirm = true), WhosThereView.Family(listOf("mayaaaaa", "arjunnnn")), WhosThereView.Shared)
    views.forEach { v ->
      assertEquals(WhosThereView.Shared, permitted(v, guests = true))
      assertEquals(WhosThereView.Shared, permitted(v, pausedUntil = now + 1))
      assertEquals(WhosThereView.Shared, permitted(v, enabled = false))
      assertEquals("nothing blocks it", v, permitted(v))
      assertEquals("an ended pause blocks nothing", v, permitted(v, pausedUntil = now))
    }
  }

  @Test fun aPausedOrDeletedPersonDropsOutOfTheView() {
    val family = WhosThereView.Family(listOf("mayaaaaa", "arjunnnn"))
    val mayaPaused = listOf(maya.copy(pausedUntilMs = now + 1), arjun)
    assertEquals(WhosThereView.Personal("arjunnnn", othersNear = true), permitted(family, who = mayaPaused))
    assertEquals(WhosThereView.Shared, permitted(WhosThereView.Personal("mayaaaaa", false), who = mayaPaused))
    assertEquals(WhosThereView.Shared, permitted(family, who = emptyList()))
  }

  @Test fun onePersonGetsTheirHome() =
      assertEquals(WhosThereView.Personal("mayaaaaa", othersNear = false), WhosThereViewPolicy.select(out(listOf("mayaaaaa")), people, now))

  @Test fun someoneElseNearBlurs() =
      assertEquals(WhosThereView.Personal("mayaaaaa", othersNear = true), WhosThereViewPolicy.select(out(listOf("mayaaaaa"), faces = 2), people, now))

  @Test fun twoOrMoreIsFamilyInOneOrderHoweverTheyWereSeen() {
    val both = WhosThereView.Family(listOf("arjunnnn", "mayaaaaa"))
    assertEquals(both, WhosThereViewPolicy.select(out(listOf("mayaaaaa", "arjunnnn")), people, now))
    assertEquals(both, WhosThereViewPolicy.select(out(listOf("arjunnnn", "mayaaaaa")), people, now))
  }

  @Test fun anEarlyVerdictNeverSaysTheOthersLeft() {
    val alone = WhosThereView.Personal("mayaaaaa", othersNear = false)
    val near = alone.copy(othersNear = true)
    val one = out(listOf("mayaaaaa"))
    assertEquals(near, WhosThereViewPolicy.early(near, one, people, now))
    assertEquals("their own face matched", near, WhosThereViewPolicy.early(near.copy(picked = true), one, people, now))
    assertEquals(near, WhosThereViewPolicy.early(WhosThereView.Family(listOf("arjunnnn", "mayaaaaa")), one, people, now))
    assertEquals("the finished look does", alone, WhosThereViewPolicy.update(near, one, people, now))
    assertEquals("found alone before", alone, WhosThereViewPolicy.early(alone, one, people, now))
  }

  @Test fun privateItemsStayCoveredUntilTheLookIsFinished() {
    val one = out(listOf("mayaaaaa"))
    fun hidden(view: WhosThereView) = WhosTherePrivacy.hidePrivate(WhosTherePrivacy.Context(view, maya, inCall = false,
        hidePrivateWhenOthersNear = true, reveal = null, nowMs = now, kids = false))
    val before = listOf(WhosThereView.Shared, WhosThereView.Personal("arjunnnn", othersNear = false),
        WhosThereView.Personal("mayaaaaa", othersNear = false, confirm = true),
        WhosThereView.Personal("mayaaaaa", othersNear = true, picked = true), WhosThereView.Family(listOf("arjunnnn", "mayaaaaa")))
    for (view in before) {
      val early = WhosThereViewPolicy.early(view, one, people, now)
      assertEquals("$view: greeted at once", listOf("mayaaaaa"), WhosThereViewPolicy.people(early))
      assertTrue("$view: and covered", hidden(early))
      assertFalse("$view: alone after all", hidden(WhosThereViewPolicy.update(early, one, people, now)))
      assertTrue("$view: a second face", hidden(WhosThereViewPolicy.update(early, out(listOf("mayaaaaa"), faces = 2), people, now)))
      assertEquals("$view: a second person", WhosThereView.Family(listOf("arjunnnn", "mayaaaaa")),
          WhosThereViewPolicy.update(early, out(listOf("mayaaaaa", "arjunnnn")), people, now))
    }
  }

  @Test fun aLookThatIsCutShortFindsNobodyAlone() {
    val one = out(listOf("mayaaaaa"))
    val alone = WhosThereView.Personal("mayaaaaa", othersNear = false)
    val near = alone.copy(othersNear = true)
    fun cut(from: WhosThereView, seen: GlanceOutcome = one) = WhosThereViewPolicy.after(from, seen, people, now, finished = false)
    val greeted = WhosThereViewPolicy.early(WhosThereView.Shared, one, people, now)
    assertEquals("an app was opened before the second face was seen", near, cut(greeted))
    assertEquals("without an early greeting too", near, cut(WhosThereView.Shared))
    assertEquals("the finished look decides", alone, WhosThereViewPolicy.after(greeted, one, people, now, finished = true))
    assertEquals("found alone before", alone, cut(alone))
    assertEquals(WhosThereView.Shared, cut(near, out(emptyList(), faces = 1)))

    assertTrue("so Home looks once more", WhosThereViewPolicy.looksAgain(near, one, finished = false))
    assertFalse("covered for a reason", WhosThereViewPolicy.looksAgain(near, out(listOf("mayaaaaa"), faces = 2), finished = false))
    assertFalse(WhosThereViewPolicy.looksAgain(near, one, finished = true))
    for (view in listOf(alone, WhosThereView.Shared)) assertFalse("$view", WhosThereViewPolicy.looksAgain(view, one, finished = false))
  }

  @Test fun unknownIsShared() {
    assertEquals(WhosThereView.Shared, WhosThereViewPolicy.select(out(emptyList(), faces = 1), people, now))
    assertEquals(WhosThereView.Shared, WhosThereViewPolicy.select(GlanceOutcome.EMPTY, people, now))
  }

  @Test fun unsureAloneAsksUnsureWithOthersIsShared() {
    assertEquals(WhosThereView.Personal("mayaaaaa", othersNear = false, confirm = true),
        WhosThereViewPolicy.select(out(emptyList(), faces = 1, unsure = "mayaaaaa"), people, now))
    assertEquals(WhosThereView.Shared, WhosThereViewPolicy.select(out(emptyList(), faces = 2, unsure = "mayaaaaa"), people, now))
  }

  @Test fun pausedPeopleAreTreatedAsUnknown() {
    val paused = listOf(maya.copy(pausedUntilMs = now + 60_000), arjun)
    assertEquals(WhosThereView.Shared, WhosThereViewPolicy.select(out(listOf("mayaaaaa")), paused, now))
    // Maya's face is still in view, so Arjun's private items blur.
    assertEquals(WhosThereView.Personal("arjunnnn", othersNear = true),
        WhosThereViewPolicy.select(out(listOf("mayaaaaa", "arjunnnn")), paused, now))
    assertEquals(WhosThereView.Shared, WhosThereViewPolicy.select(out(emptyList(), faces = 1, unsure = "mayaaaaa"), paused, now))
  }

  @Test fun deletedPeopleAreIgnored() =
      assertEquals(WhosThereView.Shared, WhosThereViewPolicy.select(out(listOf("goneeeee")), people, now))

  @Test fun aSecondFaceBlursButKeepsTheHome() {
    val cur = WhosThereView.Personal("mayaaaaa", othersNear = false)
    assertEquals(cur.copy(othersNear = true), WhosThereViewPolicy.update(cur, out(listOf("mayaaaaa"), faces = 2), people, now))
    assertEquals(cur.copy(othersNear = true), WhosThereViewPolicy.update(cur, out(emptyList(), faces = 2), people, now))
    assertEquals(WhosThereView.Family(listOf("arjunnnn", "mayaaaaa")),
        WhosThereViewPolicy.update(cur, out(listOf("mayaaaaa", "arjunnnn")), people, now))
    // The owner left and someone else is alone at the Portal: their Home (or shared), not Maya's.
    assertEquals(WhosThereView.Personal("arjunnnn", othersNear = false), WhosThereViewPolicy.update(cur, out(listOf("arjunnnn")), people, now))
    assertEquals(WhosThereView.Shared, WhosThereViewPolicy.update(cur, out(emptyList(), faces = 1), people, now))
    assertEquals(WhosThereView.Shared, WhosThereViewPolicy.update(cur, GlanceOutcome.EMPTY, people, now))
    assertEquals(WhosThereView.Personal("mayaaaaa", false), WhosThereViewPolicy.update(WhosThereView.Shared, out(listOf("mayaaaaa")), people, now))
    val confirming = cur.copy(confirm = true)
    assertEquals(cur, WhosThereViewPolicy.update(confirming, out(listOf("mayaaaaa")), people, now))
    assertEquals(WhosThereView.Shared, WhosThereViewPolicy.update(confirming, out(emptyList(), faces = 2), people, now))
  }

  @Test fun peopleOfAView() {
    assertEquals(emptyList<String>(), WhosThereViewPolicy.people(WhosThereView.Shared))
    assertEquals(listOf("mayaaaaa"), WhosThereViewPolicy.people(WhosThereView.Personal("mayaaaaa", false)))
    assertEquals(listOf("a", "b"), WhosThereViewPolicy.people(WhosThereView.Family(listOf("a", "b"))))
  }

  // ---- privacy ----

  private fun priv(view: WhosThereView, owner: WhosTherePerson? = maya, inCall: Boolean = false, setting: Boolean = true,
                   reveal: Long = 0L, shownBy: String = "mayaaaaa", kids: Boolean = false) =
      WhosTherePrivacy.Context(view, owner, inCall, setting, WhosTherePrivacy.Reveal(shownBy, reveal), now, kids)

  @Test fun aShowCountsOnlyForThePersonWhoTappedIt() {
    val arjunNear = WhosThereView.Personal("arjunnnn", othersNear = true)
    assertTrue("Maya's Show, now Arjun's Home", WhosTherePrivacy.hidePrivate(priv(arjunNear, owner = arjun, reveal = now + 30_000)))
    assertFalse(WhosTherePrivacy.hidePrivate(priv(arjunNear, owner = arjun, reveal = now + 30_000, shownBy = "arjunnnn")))
    assertTrue(WhosTherePrivacy.hidePrivate(priv(WhosThereView.Family(listOf("mayaaaaa", "arjunnnn")), reveal = now + 30_000)))
  }

  @Test fun privateItemsShowOnlyToTheOwnerAlone() {
    assertFalse(WhosTherePrivacy.hidePrivate(priv(WhosThereView.Personal("mayaaaaa", false))))
    assertTrue(WhosTherePrivacy.hidePrivate(priv(WhosThereView.Personal("mayaaaaa", true))))
    assertTrue(WhosTherePrivacy.hidePrivate(priv(WhosThereView.Shared, owner = null)))
    assertTrue(WhosTherePrivacy.hidePrivate(priv(WhosThereView.Family(listOf("mayaaaaa", "arjunnnn")))))
    assertTrue(WhosTherePrivacy.hidePrivate(priv(WhosThereView.Personal("mayaaaaa", false, confirm = true))))
  }

  @Test fun kidsHaveNoPrivateItems() {
    assertTrue(WhosTherePrivacy.hidePrivate(priv(WhosThereView.Personal("leelaaaa", false), owner = leela)))
    assertFalse(WhosTherePrivacy.canReveal(priv(WhosThereView.Personal("leelaaaa", false), owner = leela)))
  }

  @Test fun kidsModeHidesAGrownUpsPrivateItemsAlsoOverShow() {
    listOf(false, true).forEach { near ->
      val view = WhosThereView.Personal("mayaaaaa", near)
      assertTrue(WhosTherePrivacy.hidePrivate(priv(view, kids = true)))
      assertTrue("Show runs", WhosTherePrivacy.hidePrivate(priv(view, reveal = now + 30_000, kids = true)))
      assertTrue("nothing hides for others here", WhosTherePrivacy.hidePrivate(priv(view, setting = false, kids = true)))
      assertFalse(WhosTherePrivacy.canReveal(priv(view, kids = true)))
    }
  }

  @Test fun kidsModeIsNamedAsTheReason() {
    fun label(view: WhosThereView, owner: WhosTherePerson = maya) =
        whosThereLabel(WhosThereUi(view = view, people = listOf(owner), hidePrivate = true, kids = true, inCall = true))
    val alone = WhosThereView.Personal(maya.id, othersNear = false)
    val why = "Kids mode on this Portal hides private items"
    listOf(alone, alone.copy(othersNear = true), alone.copy(picked = true)).forEach { assertEquals(why, label(it)) }
    assertEquals("Is this you, ${maya.name}? $why", label(alone.copy(confirm = true)))
    assertEquals("nothing of theirs is private", "Just for ${leela.name}", label(WhosThereView.Personal(leela.id, false), leela))
  }

  @Test fun theReasonGivenIsTheRealOne() {
    val alone = WhosThereUi(view = WhosThereView.Personal(maya.id, othersNear = false), people = listOf(maya), canReveal = true)
    val near = alone.copy(view = WhosThereView.Personal(maya.id, othersNear = true))
    val doubt = alone.copy(view = WhosThereView.Personal(maya.id, othersNear = false, confirm = true))
    val call = "You’re in a call, so private items are hidden"
    assertEquals(call, whosThereLabel(alone.copy(inCall = true)))
    assertEquals("Someone else is here, so private items are hidden", whosThereLabel(near.copy(inCall = true)))
    assertEquals("others near hide nothing here", call, whosThereLabel(near.copy(inCall = true, hidesNearOthers = false)))
    assertEquals(listOf("you’re in a call", "someone’s here", "you’re in a call", "not sure it’s you", "Kids mode"),
        listOf(alone.copy(inCall = true), near.copy(inCall = true), near.copy(inCall = true, hidesNearOthers = false), doubt,
            near.copy(kids = true)).map(::privatePillReason))
  }

  @Test fun callsKeepPrivateHidden() =
      assertTrue(WhosTherePrivacy.hidePrivate(priv(WhosThereView.Personal("mayaaaaa", false), inCall = true)))

  @Test fun ownerMayRevealForAWhile() {
    val near = WhosThereView.Personal("mayaaaaa", true)
    assertTrue(WhosTherePrivacy.canReveal(priv(near)))
    assertFalse(WhosTherePrivacy.hidePrivate(priv(near, reveal = now + 1)))
    assertTrue(WhosTherePrivacy.hidePrivate(priv(near, reveal = now)))
    assertFalse(WhosTherePrivacy.canReveal(priv(WhosThereView.Family(listOf("a", "b")))))
    assertFalse(WhosTherePrivacy.canReveal(priv(near.copy(confirm = true))))
    assertFalse(WhosTherePrivacy.canReveal(priv(near, owner = null)))
  }

  @Test fun theHideWhenOthersNearSettingCanBeTurnedOff() =
      assertFalse(WhosTherePrivacy.hidePrivate(priv(WhosThereView.Personal("mayaaaaa", true), setting = false)))

  // ---- indicator ----

  private val ind = IndicatorInputs(enabled = true, enrolled = 1, modelsError = null, looking = false,
      view = WhosThereView.Shared, pausedUntilMs = 0L, inCall = false, quietHours = false, debugIgnoreQuiet = false,
      quietEndMinute = 480, lastGlanceDark = false, lastGlanceCovered = false, nowMs = now)

  @Test fun indicatorStates() {
    val p = WhosThereIndicatorPolicy
    assertEquals(WhosThereIndicator.Hidden, p.of(ind.copy(enabled = false)))
    assertEquals(WhosThereIndicator.Hidden, p.of(ind.copy(enrolled = 0)))
    assertEquals(WhosThereIndicator.Unavailable("x"), p.of(ind.copy(modelsError = "x")))
    assertEquals(WhosThereIndicator.Ready, p.of(ind))
    assertEquals(WhosThereIndicator.Looking, p.of(ind.copy(looking = true, view = WhosThereView.Personal("m", false))))
    assertEquals(WhosThereIndicator.Paused(now + 5), p.of(ind.copy(pausedUntilMs = now + 5)))
    assertEquals(WhosThereIndicator.Recognised("m", unsure = true, othersNear = false),
        p.of(ind.copy(view = WhosThereView.Personal("m", false, confirm = true))))
    assertEquals(WhosThereIndicator.Family(listOf("a", "b")), p.of(ind.copy(view = WhosThereView.Family(listOf("a", "b")))))
    assertEquals(WhosThereIndicator.InCall, p.of(ind.copy(inCall = true)))
    assertEquals(WhosThereIndicator.QuietHours(480), p.of(ind.copy(quietHours = true)))
    assertEquals(WhosThereIndicator.Ready, p.of(ind.copy(quietHours = true, debugIgnoreQuiet = true)))
    assertEquals(WhosThereIndicator.CameraCovered, p.of(ind.copy(lastGlanceCovered = true, lastGlanceDark = true)))
    assertEquals(WhosThereIndicator.TooDark, p.of(ind.copy(lastGlanceDark = true)))
  }

  @Test fun clockLabels() {
    assertEquals("8:00", WhosThereIndicatorPolicy.clock(480, use24 = true))
    assertEquals("6:30", WhosThereIndicatorPolicy.clock(1110, use24 = false))
    assertEquals("12:05", WhosThereIndicatorPolicy.clock(5, use24 = false))
    assertEquals("0:05", WhosThereIndicatorPolicy.clock(1445, use24 = true))
  }

  @Test fun aHomePickedInNotYouNeverRevealsPrivateItemsUntilTheFaceMatches() {
    val picked = WhosThereView.Personal("mayaaaaa", othersNear = true, picked = true)
    // Even with "hide when others are near" off and Show tapped, a tap is not a face match.
    assertTrue(WhosTherePrivacy.hidePrivate(priv(picked, setting = false)))
    assertFalse(WhosTherePrivacy.canReveal(priv(picked)))
    // The camera then recognises Maya alone: her Home is verified and behaves normally again.
    val matched = WhosThereViewPolicy.update(picked, out(listOf("mayaaaaa")), listOf(maya, arjun), 0L)
    assertEquals(WhosThereView.Personal("mayaaaaa", othersNear = false), matched)
    assertFalse(WhosTherePrivacy.hidePrivate(priv(matched)))
  }

  /** The person left, or Guest mode began, while "Hi Ada" was still on screen: the launcher crashed on the empty list. */
  @Test fun theHiChipLeavesWithTheNamesItCameWith() {
    assertEquals(listOf("Ada"), whosThereHiNames(present = emptyList(), last = listOf("Ada")))
    assertEquals(listOf("Ben"), whosThereHiNames(present = listOf("Ben"), last = listOf("Ada")))
    val source = java.io.File("src/main/java/com/immortal/launcher/WhosThereHomeUi.kt").readText()
    val chip = source.substringAfter("fun WhosThereHiChip(").substringBefore("\n}\n")
    assertFalse("the leaving chip must never ask an empty list for its first name", ".first()" in chip)
  }
}
