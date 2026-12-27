/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoomLookFixtures.MemoryStore
import com.immortal.launcher.RoomLookFixtures.at
import com.immortal.launcher.RoomLookFixtures.fine
import com.immortal.launcher.RoomLookFixtures.nights
import com.immortal.launcher.RoomLookFixtures.pairing
import com.immortal.launcher.RoomLookFixtures.person
import com.immortal.launcher.RoomLookFixtures.plus
import com.immortal.launcher.RoomLookFixtures.repository
import com.immortal.launcher.RoomLookFixtures.zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every reason a room picture is refused, and how a permission ends. */
class RoomLookPolicyTest {
  private val noon = at("12:00")
  private val minute = RoomLookLimits.MINUTE_MS
  private val hour = RoomLookLimits.HOUR_MS

  /** A paired gate with pictures allowed at [now]. */
  private fun allowed(time: RoomLookTime = RoomLookTime.FOUR_HOURS, now: RoomLookMoment = noon,
                      store: MemoryStore = MemoryStore()): RoomLookGate {
    val gate = RoomLookGate(repository(store))
    assertNull(gate.pair(pairing, person))
    assertNull(gate.allow(time, now, person, fine))
    return gate
  }

  private fun why(start: RoomLookStart): RoomLookRefusal? = (start as? RoomLookStart.Refused)?.why

  private fun go(gate: RoomLookGate, now: RoomLookMoment): RoomLookTicket {
    val start = gate.begin(now, fine)
    assertTrue("refused: ${why(start)}", start is RoomLookStart.Go)
    return (start as RoomLookStart.Go).ticket
  }

  // --- the Portal as it is now ------------------------------------------------------------------

  @Test fun aPictureIsPossibleWhenEverythingIsRight() { go(allowed(), noon.plus(minute)) }

  @Test fun everyUnsafeFactRefuses() {
    val cases = listOf(
        fine.copy(cameraGranted = false) to RoomLookRefusal.NO_CAMERA_PERMISSION,
        fine.copy(inFront = false) to RoomLookRefusal.NOT_IN_FRONT,
        fine.copy(screenAwake = false) to RoomLookRefusal.SCREEN_NOT_AWAKE,
        fine.copy(screenBright = false) to RoomLookRefusal.SCREEN_DIM,
        fine.copy(inCall = true) to RoomLookRefusal.IN_CALL,
        fine.copy(jarvisTalking = true) to RoomLookRefusal.JARVIS,
        fine.copy(alarm = true) to RoomLookRefusal.ALARM,
        fine.copy(kidsMode = true) to RoomLookRefusal.KIDS_MODE,
        fine.copy(guestMode = true) to RoomLookRefusal.GUEST_MODE,
        fine.copy(recognitionPaused = true) to RoomLookRefusal.RECOGNITION_PAUSED)
    cases.forEach { (facts, expected) -> assertEquals(expected, why(allowed().begin(noon, facts))) }
  }

  @Test fun anythingThatCannotBeReadRefuses() {
    val cases = listOf(
        fine.copy(cameraGranted = null) to RoomLookRefusal.NO_CAMERA_PERMISSION,
        fine.copy(inFront = null) to RoomLookRefusal.NOT_IN_FRONT,
        fine.copy(screenAwake = null) to RoomLookRefusal.SCREEN_NOT_AWAKE,
        fine.copy(screenBright = null) to RoomLookRefusal.SCREEN_DIM,
        fine.copy(inCall = null) to RoomLookRefusal.IN_CALL,
        fine.copy(jarvisTalking = null) to RoomLookRefusal.JARVIS,
        fine.copy(alarm = null) to RoomLookRefusal.ALARM,
        fine.copy(kidsMode = null) to RoomLookRefusal.KIDS_MODE,
        fine.copy(guestMode = null) to RoomLookRefusal.GUEST_MODE,
        fine.copy(recognitionPaused = null) to RoomLookRefusal.RECOGNITION_PAUSED,
        fine.copy(quiet = null) to RoomLookRefusal.QUIET_HOURS)
    cases.forEach { (facts, expected) -> assertEquals(expected, why(allowed().begin(noon, facts))) }
  }

  @Test fun aTestPictureNeedsNoPairingButTheSameRoom() {
    assertNull(RoomLookPolicy.testRefusal(noon, fine.copy(haMark = null)))
    assertEquals(RoomLookRefusal.QUIET_HOURS, RoomLookPolicy.testRefusal(at("23:00"), fine))
    assertEquals(RoomLookRefusal.QUIET_HOURS, RoomLookPolicy.testRefusal(noon, fine.copy(quiet = null)))
    assertEquals(RoomLookRefusal.SCREEN_DIM, RoomLookPolicy.testRefusal(noon, fine.copy(screenBright = false)))
    assertEquals(RoomLookRefusal.IN_CALL, RoomLookPolicy.testRefusal(noon, fine.copy(inCall = true)))
    assertEquals(RoomLookRefusal.ALARM, RoomLookPolicy.testRefusal(noon, fine.copy(alarm = true)))
    assertEquals(RoomLookRefusal.RECOGNITION_PAUSED, RoomLookPolicy.testRefusal(noon, fine.copy(recognitionPaused = null)))
  }

  @Test fun aTestPictureNeedsATouchAtThePortalButNoHold() {
    assertTrue(person.copy(held = false).here)
    assertTrue(!person.copy(remoteQuiet = false).here)
    assertTrue(!person.copy(appUpMs = CallInPerson.REMOTE_QUIET_MS - 1).here)
    assertTrue(!person.copy(held = false).present)
  }

  @Test fun aPassingRefusalKeepsThePermission() {
    val gate = allowed()
    assertEquals(RoomLookRefusal.IN_CALL, why(gate.begin(noon, fine.copy(inCall = true))))
    go(gate, noon.plus(minute))
  }

  @Test fun aRefusedRequestIsNotCounted() {
    val gate = allowed()
    repeat(30) { assertEquals(RoomLookRefusal.SCREEN_DIM, why(gate.begin(noon, fine.copy(screenBright = false)))) }
    go(gate, noon)
  }

  // --- turning it on ----------------------------------------------------------------------------

  @Test fun offUntilSomeoneAllowsIt() {
    val gate = RoomLookGate(repository())
    assertEquals(RoomLookRefusal.NOT_PAIRED, why(gate.begin(noon, fine)))
    assertEquals(RoomLookRefusal.NOT_PAIRED, gate.allow(RoomLookTime.ONE_HOUR, noon, person, fine))
    assertNull(gate.pair(pairing, person))
    assertEquals(RoomLookRefusal.NOT_ALLOWED, why(gate.begin(noon, fine)))
  }

  @Test fun onlySomeoneAtThePortalPairsOrAllows() {
    val absent = listOf(person.copy(held = false), person.copy(remoteQuiet = false),
        person.copy(appUpMs = CallInPerson.REMOTE_QUIET_MS - 1))
    absent.forEach { p ->
      val gate = RoomLookGate(repository())
      assertEquals(RoomLookRefusal.NEEDS_PERSON, gate.pair(pairing, p))
      assertNull(gate.pair(pairing, person))
      assertEquals(RoomLookRefusal.NEEDS_PERSON, gate.allow(RoomLookTime.ONE_HOUR, noon, p, fine))
      assertEquals(RoomLookRefusal.NOT_ALLOWED, why(gate.begin(noon, fine)))
    }
  }

  @Test fun itCannotBeAllowedInOrWithUnreadableQuietHours() {
    val gate = RoomLookGate(repository())
    assertNull(gate.pair(pairing, person))
    assertEquals(RoomLookRefusal.QUIET_HOURS, gate.allow(RoomLookTime.ONE_HOUR, at("23:00"), person, fine))
    assertEquals(RoomLookRefusal.QUIET_HOURS, gate.allow(RoomLookTime.ONE_HOUR, noon, person, fine.copy(quiet = null)))
    assertNull(gate.allowedUntil(noon, nights, zone))
  }

  @Test fun turningItOffAlsoStopsARequestUnderWay() {
    val gate = allowed()
    val ticket = go(gate, noon)
    assertNull(gate.check(ticket, noon, fine))
    gate.stop()
    assertEquals(RoomLookRefusal.NOT_ALLOWED, gate.check(ticket, noon, fine))
  }

  @Test fun aCallThatStartsDuringTheCountdownStopsIt() {
    val gate = allowed()
    val ticket = go(gate, noon)
    assertEquals(RoomLookRefusal.IN_CALL, gate.check(ticket, noon.plus(3_000), fine.copy(inCall = true)))
  }

  // --- the end of a permission ------------------------------------------------------------------

  @Test fun itEndsAtItsTime() {
    val gate = allowed(RoomLookTime.ONE_HOUR)
    assertEquals(noon.wallMs + hour, gate.allowedUntil(noon, nights, zone))
    go(gate, noon.plus(hour - 1))
    assertEquals(RoomLookRefusal.TIME_UP, why(gate.begin(noon.plus(hour), fine)))
    assertEquals("over for good", RoomLookRefusal.NOT_ALLOWED, why(gate.begin(noon.plus(1), fine)))
  }

  @Test fun quietHoursEndItEarly() {
    val evening = at("21:30")
    val gate = allowed(RoomLookTime.FOUR_HOURS, evening)
    assertEquals(at("22:00").wallMs, gate.allowedUntil(evening, nights, zone))
    assertEquals(RoomLookRefusal.QUIET_HOURS, why(gate.begin(evening.plus(30 * minute), fine)))
    assertEquals(RoomLookRefusal.NOT_ALLOWED, why(gate.begin(evening.plus(30 * minute), fine.copy(quiet = nights.copy(on = false)))))
  }

  @Test fun quietHoursThatCameAndWentEndItToo() {
    val nap = RoomLookQuiet(on = true, startMin = 13 * 60, endMin = 13 * 60 + 30)
    val gate = allowed() // granted with the nightly quiet hours; moved to a nap afterwards
    assertEquals(at("13:00").wallMs, gate.allowedUntil(noon, nap, zone))
    assertEquals(RoomLookRefusal.QUIET_HOURS, why(gate.begin(noon.plus(2 * hour), fine.copy(quiet = nap))))
  }

  @Test fun untilQuietHoursIsTwelveHoursAtMost() {
    val off = nights.copy(on = false)
    assertEquals(noon.wallMs + 12 * hour, RoomLookWindow.grant(RoomLookTime.UNTIL_QUIET, noon, off, zone).endWallMs)
    assertEquals(at("22:00").wallMs, RoomLookWindow.grant(RoomLookTime.UNTIL_QUIET, noon, nights, zone).endWallMs)
    val sameStartAndEnd = nights.copy(endMin = nights.startMin)
    assertNull(RoomLookWindow.nextQuietStart(noon.wallMs, sameStartAndEnd, zone))
  }

  @Test fun aRestartEndsIt() {
    val store = MemoryStore()
    val gate = allowed(store = store)
    assertEquals(RoomLookRefusal.RESTARTED, why(gate.begin(at("12:01", upMs = 1_000, boot = RoomLookFixtures.BOOT + 1), fine)))
    // The app alone restarting: the pairing is still there, the permission is not.
    allowed(store = store)
    assertEquals(RoomLookRefusal.NOT_ALLOWED, why(RoomLookGate(repository(store)).begin(noon, fine)))
  }

  @Test fun anUnknownBootCountCannotBeAllowed() {
    val gate = RoomLookGate(repository())
    assertNull(gate.pair(pairing, person))
    assertEquals(RoomLookRefusal.RESTARTED, gate.allow(RoomLookTime.ONE_HOUR, noon.copy(boot = -1), person, fine))
  }

  @Test fun settingTheClockNeverAddsTime() {
    val back = noon.plus(hour).let { it.copy(wallMs = it.wallMs - 5 * hour) } // 08:00 again, an hour later
    assertEquals(RoomLookRefusal.TIME_UP, why(allowed(RoomLookTime.ONE_HOUR).begin(back, fine)))
    val forward = noon.plus(minute).let { it.copy(wallMs = it.wallMs + 2 * hour) }
    assertEquals(RoomLookRefusal.TIME_UP, why(allowed(RoomLookTime.ONE_HOUR).begin(forward, fine)))
  }

  // --- Home Assistant changed ---------------------------------------------------------------------

  @Test fun anotherHomeAssistantVoidsThePairingForGood() {
    val store = MemoryStore()
    val gate = allowed(store = store)
    val other = RoomLookPairing.mark("https://other.example", "fixture-token")
    assertEquals(RoomLookRefusal.HA_CHANGED, why(gate.begin(noon, fine.copy(haMark = other))))
    assertEquals(RoomLookRefusal.NOT_PAIRED, why(gate.begin(noon, fine)))
    assertNull(repository(store).state.pairing)
  }

  @Test fun aNewTokenCountsAsAChange() {
    assertFalse(RoomLookPairing.mark("https://ha.example", "a") == RoomLookPairing.mark("https://ha.example", "b"))
    assertNull(RoomLookPairing.mark("https://ha.example", ""))
    assertNull(RoomLookPairing.mark("", "a"))
  }

  @Test fun noSavedConnectionEndsThePermissionButKeepsThePairing() {
    val store = MemoryStore()
    val gate = allowed(store = store)
    assertEquals(RoomLookRefusal.HA_CHANGED, why(gate.begin(noon, fine.copy(haMark = null))))
    assertEquals(RoomLookRefusal.NOT_ALLOWED, why(gate.begin(noon, fine)))
    assertNotNull(repository(store).state.pairing)
  }

  @Test fun forgettingNeedsNobodyAndKeepsTheDaysCount() {
    val store = MemoryStore()
    val gate = allowed(store = store)
    gate.finished(go(gate, noon))
    assertEquals(RoomLookForgotten.DONE, gate.forget { })
    assertNull(gate.pair(pairing, person))
    assertNull(gate.allow(RoomLookTime.ONE_HOUR, noon, person, fine))
    assertEquals(RoomLookRefusal.ONE_A_MINUTE, why(gate.begin(noon.plus(1), fine)))
  }

  @Test fun forgettingTriesTheCardBeforeItErasesTheSecret() {
    val store = MemoryStore()
    val gate = allowed(store = store)
    val repo = repository(store)
    assertTrue(repo.oweCard(RoomLookFixtures.target))
    val gateOverIt = RoomLookGate(repo)
    var secretsAtTheTry = 0
    assertEquals(RoomLookForgotten.CARD_FAILED, gateOverIt.forget {
      secretsAtTheTry = listOfNotNull(repo.state.pairing).size + repo.state.owedCards.size
    })
    assertEquals(2, secretsAtTheTry)
    assertEquals(RoomLookState(), RoomLookCodec.decode(store.text))
    // An unexpected failure changes nothing about the erasing (no card was owed here); a store that can't be written says so.
    assertEquals(RoomLookForgotten.DONE, gate.forget { error("broken") })
    assertNull(gate.pair(pairing, person))
    store.broken = true
    assertEquals(RoomLookForgotten.NOT_ERASED, gate.forget { })
  }

  @Test fun everyEndOfAPermissionIsReportedOnce() {
    var ends = 0
    val gate = RoomLookGate(repository()) { ends++ }
    fun again() { assertNull(gate.allow(RoomLookTime.ONE_HOUR, noon, person, fine)) }
    assertNull(gate.pair(pairing, person))
    assertEquals(0, ends)
    again(); gate.stop(); gate.stop()
    assertEquals(1, ends)
    again(); gate.begin(noon.plus(hour), fine)
    assertEquals(2, ends)
    again(); gate.allowedUntil(noon.plus(hour), nights, zone)
    assertEquals(3, ends)
    again(); gate.begin(noon, fine.copy(inCall = true))
    assertEquals("a call only refuses", 3, ends)
    gate.forget { }
    assertEquals(4, ends)
  }

  // --- one at a time ----------------------------------------------------------------------------

  @Test fun oneRequestAtATime() {
    val gate = allowed()
    val first = go(gate, noon)
    val later = noon.plus(2 * minute)
    assertEquals(RoomLookRefusal.ALREADY_RUNNING, why(gate.begin(later, fine)))
    gate.finished(first)
    val second = go(gate, later)
    gate.finished(first) // a late end of the first one
    assertEquals(RoomLookRefusal.ALREADY_RUNNING, why(gate.begin(later.plus(2 * minute), fine)))
    gate.finished(second)
    go(gate, later.plus(2 * minute))
  }

  @Test fun aRequestThatCannotBeCountedIsRefused() {
    val store = MemoryStore()
    val gate = allowed(store = store)
    store.broken = true
    assertEquals(RoomLookRefusal.NOT_STORED, why(gate.begin(noon, fine)))
    store.broken = false
    go(gate, noon)
  }
}
