/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoomLookFixtures.at
import com.immortal.launcher.RoomLookFixtures.fine
import com.immortal.launcher.RoomLookFixtures.pairing
import com.immortal.launcher.RoomLookFixtures.person
import com.immortal.launcher.RoomLookFixtures.plus
import com.immortal.launcher.RoomLookFixtures.repository
import com.immortal.launcher.RoomLookFixtures.zone
import java.io.File
import java.util.Locale
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the picture screen stands on: its pass, the turn of the picture, the brightness, the microphone, the words. */
class RoomLookScreenTest {
  private class Ask : RoomLookAsk {
    var finished = 0
    override val title = "ask"
    override fun refusal(now: RoomLookMoment, facts: RoomLookFacts): RoomLookRefusal? = null
    override fun finished() { finished++ }
  }

  private val notSent = { _: RoomLookTicket, _: RoomLookPicture, _: () -> Long -> error("not sent here") }

  // --- the pass ----------------------------------------------------------------------------------

  private val timers = mutableListOf<() -> Unit>()
  private fun later(delayMs: Long, task: () -> Unit) {
    assertEquals(RoomLookPass.VALID_MS, delayMs)
    timers += task
  }

  @Test fun withoutAPassNothingOpens() = assertNull(RoomLookPass(::later).take(1_000))

  @Test fun aPassWorksOnce() {
    val pass = RoomLookPass(::later)
    val ask = Ask()
    pass.give(ask, 1_000)
    assertSame(ask, pass.take(1_000 + RoomLookPass.VALID_MS))
    assertNull(pass.take(1_000))
    assertEquals("the screen finishes it", 0, ask.finished)
  }

  @Test fun anUnusedPassEndsItsRequest() {
    val pass = RoomLookPass(::later)
    val late = Ask()
    pass.give(late, 1_000)
    assertNull(pass.take(1_001 + RoomLookPass.VALID_MS))
    val replaced = Ask()
    val dropped = Ask()
    pass.give(replaced, 1_000)
    pass.give(dropped, 1_000)
    pass.drop()
    assertNull(pass.take(1_000))
    assertEquals(listOf(1, 1, 1), listOf(late.finished, replaced.finished, dropped.finished))
  }

  @Test fun aPassNobodyTakesEndsByItself() {
    val noon = at("12:00")
    val gate = RoomLookGate(repository())
    assertNull(gate.pair(pairing, person))
    assertNull(gate.allow(RoomLookTime.FOUR_HOURS, noon, person, fine))
    val pass = RoomLookPass(::later)
    pass.give(RoomLookRequest(gate, (gate.begin(noon, fine) as RoomLookStart.Go).ticket, notSent), 1_000)
    timers.single()()
    assertTrue("not already running", gate.begin(noon.plus(RoomLookLimits.HOUR_MS), fine) is RoomLookStart.Go)
    assertNull(pass.take(1_000))
  }

  @Test fun anOlderTimerLeavesTheNextPassAlone() {
    val pass = RoomLookPass(::later)
    val ask = Ask()
    pass.give(ask, 1_000)
    assertSame(ask, pass.take(1_000))
    pass.give(ask, 4_000)
    timers.first()()
    assertSame(ask, pass.take(6_000))
    timers.last()()
    assertEquals("a taken one is the screen's to finish", 0, ask.finished)
  }

  @Test fun moreTapsWhileTheScreenStartsDoNothing() {
    val tap = RoomLookTap()
    assertTrue(tap.starts(1_000))
    assertFalse(tap.starts(1_100))
    tap.over()
    assertTrue(tap.starts(1_200))
    assertTrue("a screen that never came", tap.starts(1_200 + RoomLookPass.VALID_MS))
  }

  @Test fun aRequestIsCheckedByTheGateAndGivenBack() {
    val noon = at("12:00")
    val gate = RoomLookGate(repository())
    assertNull(gate.pair(pairing, person))
    assertNull(gate.allow(RoomLookTime.FOUR_HOURS, noon, person, fine))
    val ask = RoomLookRequest(gate, (gate.begin(noon, fine) as RoomLookStart.Go).ticket, notSent)
    assertNull(ask.refusal(noon, fine))
    assertEquals(RoomLookRefusal.IN_CALL, ask.refusal(noon, fine.copy(inCall = true)))
    val later = noon.plus(RoomLookLimits.HOUR_MS)
    assertEquals(RoomLookStart.Refused(RoomLookRefusal.ALREADY_RUNNING), gate.begin(later, fine))
    repeat(2) { ask.finished() }
    assertTrue(gate.begin(later, fine) is RoomLookStart.Go)
    assertEquals(RoomLookRefusal.NOT_RUNNING, ask.refusal(later, fine))
  }

  // --- sending -----------------------------------------------------------------------------------

  private fun picture() = checkNotNull(RoomLookPicture.of(byteArrayOf(-1, 0xD8.toByte(), -1, 0xDA.toByte(), 0, 3, 1, 7, -1, 0xD9.toByte())))

  @Test fun theTestPictureNeverLeaves() {
    assertFalse(RoomLookTryHere.leaves)
    val mine = picture()
    assertEquals(RoomLookDelivery(RoomLookSent.NOT_ALLOWED), RoomLookTryHere.send(mine, { at("12:00") }, { fine }))
    assertNull("wiped all the same", mine.bytes())
  }

  /** What a post is told each time it asks, as the room changes under it. */
  @Test fun aPostAsksAboutThisRequestAndTheRoomEachTime() {
    val noon = at("12:00")
    val gate = RoomLookGate(repository())
    assertNull(gate.pair(pairing, person))
    assertNull(gate.allow(RoomLookTime.ONE_HOUR, noon, person, fine))
    val ticket = (gate.begin(noon, fine) as RoomLookStart.Go).ticket
    var facts = fine
    val left = mutableListOf<Boolean>()
    val ask = RoomLookRequest(gate, ticket) { sentFor, _, leftMs ->
      assertSame(ticket, sentFor)
      left += leftMs() > 0
      facts = fine.copy(jarvisTalking = true) // the wake word opens the microphone again
      left += leftMs() > 0
      facts = fine.copy(inCall = true)
      left += leftMs() > 0
      facts = fine
      gate.stop() // the permission ends during the post
      left += leftMs() > 0
      RoomLookDelivery(RoomLookSent.CANCELLED)
    }
    assertTrue(ask.leaves)
    assertEquals(RoomLookSent.CANCELLED, ask.send(picture(), { noon }, { facts }).result)
    assertEquals(listOf(true, true, false, false), left)
  }

  @Test fun leavingTheScreenStopsThePost() {
    val noon = at("12:00")
    val gate = RoomLookGate(repository())
    assertNull(gate.pair(pairing, person))
    assertNull(gate.allow(RoomLookTime.ONE_HOUR, noon, person, fine))
    lateinit var ask: RoomLookRequest
    ask = RoomLookRequest(gate, (gate.begin(noon, fine) as RoomLookStart.Go).ticket) { _, _, leftMs ->
      ask.finished()
      RoomLookDelivery(if (leftMs() == 0L) RoomLookSent.CANCELLED else RoomLookSent.SENT)
    }
    assertEquals(RoomLookSent.CANCELLED, ask.send(picture(), { noon }, { fine }).result)
  }

  // --- a press ---------------------------------------------------------------------------------

  /** Everything the room may be doing: refused, and not counted against the limits. */
  @Test fun aPressAtTheWrongMomentChangesNothing() {
    val noon = at("12:00")
    val gate = RoomLookGate(repository())
    fun press(facts: RoomLookFacts = fine, remoteQuiet: Boolean = true) =
        (RoomLookOnPress.begin(gate, noon, facts, remoteQuiet) as? RoomLookStart.Refused)?.why
    assertEquals(RoomLookRefusal.NOT_PAIRED, press())
    assertNull(gate.pair(pairing, person))
    assertEquals(RoomLookRefusal.NOT_ALLOWED, press())
    assertNull(gate.allow(RoomLookTime.ONE_HOUR, noon, person, fine))
    assertEquals("the phone remote taps", RoomLookRefusal.NEEDS_PERSON, press(remoteQuiet = false))
    mapOf(fine.copy(screenAwake = false) to RoomLookRefusal.SCREEN_NOT_AWAKE, fine.copy(screenBright = false) to RoomLookRefusal.SCREEN_DIM,
        fine.copy(inFront = false) to RoomLookRefusal.NOT_IN_FRONT, fine.copy(inCall = true) to RoomLookRefusal.IN_CALL,
        fine.copy(alarm = true) to RoomLookRefusal.ALARM, fine.copy(kidsMode = true) to RoomLookRefusal.KIDS_MODE,
        fine.copy(guestMode = true) to RoomLookRefusal.GUEST_MODE).forEach { (facts, why) -> assertEquals(why, press(facts)) }
    assertNull("still allowed, and the first one counted", press())
    assertEquals(RoomLookRefusal.ALREADY_RUNNING, press())
  }

  @Test fun quietHoursEndThePermissionAtAPress() {
    val gate = RoomLookGate(repository())
    assertNull(gate.pair(pairing, person))
    assertNull(gate.allow(RoomLookTime.FOUR_HOURS, at("21:00"), person, fine))
    val night = at("22:00", upMs = RoomLookFixtures.UP + RoomLookLimits.HOUR_MS)
    assertEquals(RoomLookStart.Refused(RoomLookRefusal.QUIET_HOURS), RoomLookOnPress.begin(gate, night, fine, true))
    assertFalse(gate.stillAllowed(night, fine))
  }

  // --- where a press may land --------------------------------------------------------------------

  @Test fun aPressCoversOnlyAFreeHomeAndThePhotoScreen() {
    assertTrue(RoomLookFront.mayCover(HomeActivity::class.java) { true })
    assertFalse("something is open on Home", RoomLookFront.mayCover(HomeActivity::class.java) { false })
    assertTrue(RoomLookFront.mayCover(PhotoFramePreviewActivity::class.java) { false })
    listOf(CallMessageActivity::class.java, WhosThereEnrolActivity::class.java, BriefingActivity::class.java,
        RoomLookActivity::class.java, android.app.Activity::class.java).forEach { assertFalse(it.simpleName, RoomLookFront.mayCover(it) { true }) }
  }

  @Test fun aHomeThatDoesNotAnswerIsNotFree() {
    val old = { true }
    val new = { true }
    assertFalse(RoomLookHome.free())
    RoomLookHome.shown(old)
    RoomLookHome.shown(new)
    RoomLookHome.gone(old)
    assertTrue("the newer Home still answers", RoomLookHome.free())
    RoomLookHome.gone(new)
    assertFalse(RoomLookHome.free())
    val broken: () -> Boolean = { error("broken") }
    RoomLookHome.shown(broken)
    assertFalse(RoomLookHome.free())
    RoomLookHome.gone(broken)
  }

  // --- later --------------------------------------------------------------------------------------

  private fun laterThreads() = Thread.getAllStackTraces().keys.count { it.name == RoomLookLater.THREAD }

  private fun assertLaterThreadEnds() {
    val end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20)
    while (laterThreads() > 0 && System.nanoTime() < end) Thread.sleep(20)
    assertEquals(0, laterThreads())
  }

  /** An owed card waits two minutes or more: nothing wakes the Portal in between, but an earlier task comes first. */
  @Test fun laterWorkSleepsUntilTheNextTaskIsDue() {
    val clock = java.util.concurrent.atomic.AtomicLong()
    val waits = java.util.concurrent.CopyOnWriteArrayList<Long>()
    val ran = java.util.concurrent.CopyOnWriteArrayList<String>()
    val later = RoomLookLater(clock::get, { changed, ns ->
      waits += java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(ns)
      changed.awaitNanos(ns)
    })
    val first = java.util.concurrent.CountDownLatch(1)
    val last = java.util.concurrent.CountDownLatch(1)
    later.run(120_000) { ran += "card" }
    later.run(0) { ran += "now"; first.countDown() }
    assertTrue(first.await(10, java.util.concurrent.TimeUnit.SECONDS))
    clock.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(200))
    later.run(0) { ran += "last"; last.countDown() }
    assertTrue(last.await(10, java.util.concurrent.TimeUnit.SECONDS))
    assertEquals(listOf("now", "card", "last"), ran)
    assertTrue("$waits", waits.all { it == 120L })
    assertLaterThreadEnds()
  }

  @Test fun laterWorkRunsEvenAfterAFailedTaskAndItsThreadEnds() {
    val warned = java.util.concurrent.CopyOnWriteArrayList<String>()
    val later = RoomLookLater { warned += it }
    val done = java.util.concurrent.CountDownLatch(1)
    assertEquals("no thread before the first task", 0, laterThreads())
    later.run(0) { error("secret text") }
    later.run(10) { done.countDown() }
    assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
    assertEquals(listOf("room picture task failed: IllegalStateException"), warned)
    assertLaterThreadEnds()
  }

  // --- upright -----------------------------------------------------------------------------------

  /** 4x2 with two chroma pairs: Y rows abcd, efgh; then V1 U1 V2 U2. */
  private val flat = "abcdefgh1a2b".toByteArray()

  private fun turned(degrees: Int) = String(RoomLookTurn.nv21(flat, 4, 2, degrees))

  @Test fun aPictureTurnsClockwise() {
    assertEquals("abcdefgh1a2b", turned(0))
    assertEquals("eafbgchd1a2b", turned(90))
    assertEquals("hgfedcba2b1a", turned(180))
    assertEquals("dhcgbfae2b1a", turned(270))
  }

  @Test fun aQuarterAndThreeQuartersIsTheSamePictureAgain() {
    val src = ByteArray(8 * 6 * 3 / 2) { it.toByte() }
    assertArrayEquals(src, RoomLookTurn.nv21(RoomLookTurn.nv21(src, 8, 6, 90), 6, 8, 270))
  }

  @Test fun onlyAnUprightMiniTurnsThePicture() {
    (0..3).forEach { assertEquals(0, RoomLookTurn.picture(portrait = false, display = it)) }
    assertEquals(listOf(270, 90, 270, 270), (0..3).map { RoomLookTurn.picture(portrait = true, display = it) })
    assertEquals("mirrored, so the other way", listOf(90, 270, 90, 90), (0..3).map { RoomLookTurn.preview(portrait = true, display = it) })
    assertEquals(0, RoomLookTurn.preview(portrait = false, display = 1))
  }

  // --- the facts --------------------------------------------------------------------------------

  @Test fun theScreenIsBrightFromItsThreshold() {
    val limit = RoomLookBrightness.BRIGHT_PERCENT
    assertEquals(true, RoomLookBrightness.bright(-1f, limit))
    assertEquals(false, RoomLookBrightness.bright(-1f, limit - 1))
    assertNull(RoomLookBrightness.bright(-1f, null))
    assertEquals("the window's own brightness wins", false, RoomLookBrightness.bright(0.05f, 100))
    assertEquals(true, RoomLookBrightness.bright(1f, null))
  }

  @Test fun theWakeWordsOwnRecordingIsNotSomeoneTalking() {
    val mic = RoomLookMicWatch()
    assertTrue("a recording and no wake word", mic.busy(1, false, 0))
    assertFalse(mic.busy(1, true, 1_000))
    assertTrue(mic.busy(2, true, 1_000))
    assertFalse("still closing", mic.busy(1, false, 1_000 + RoomLookMicWatch.GRACE_MS))
    assertTrue(mic.busy(1, false, 1_001 + RoomLookMicWatch.GRACE_MS))
    assertFalse(mic.busy(0, false, 99_000))
  }

  // --- the words --------------------------------------------------------------------------------

  @Test fun theLineSaysWhenItEnds() {
    val six = at("18:00").wallMs
    assertEquals("Pictures allowed until 6:00 PM", RoomLookCopy.allowedUntil(six, zone, use24 = false, locale = Locale.US))
    assertEquals("Pictures allowed until 18:00", RoomLookCopy.allowedUntil(six, zone, use24 = true, locale = Locale.US))
  }

  @Test fun theWordsAreTheAgreedOnes() {
    assertEquals("Let Home Assistant ask for a picture", RoomLookCopy.SWITCH)
    assertEquals("Off unless someone turns it on here. One picture at a time, never sound. Everyone in the room sees a countdown " +
        "and can say no. It works while Home is showing with nothing open, and over the photos. When the Portal’s own screensaver " +
        "shows them, Hearthpane’s photos come first, which takes a few seconds. " +
        "Overnight, or when the Portal reports nobody there, a press then does nothing.", RoomLookCopy.HELP)
    assertEquals(listOf("For 1 hour", "For 4 hours", "Until quiet hours (12 hours at most)"), RoomLookTime.entries.map(RoomLookCopy::time))
    assertEquals("Home Assistant wants a picture of this room.", RoomLookCopy.HA_TITLE)
    assertEquals("Camera covered or too dark", RoomLookCopy.end(RoomLookEnd.CoveredOrDark))
    assertEquals("Sent to Home Assistant 3:42 PM", RoomLookCopy.end(RoomLookEnd.Sent(
        RoomLookCopy.clock(at("15:42").wallMs, zone, use24 = false, locale = Locale.US))))
  }

  @Test fun aHomeAssistantWithoutHttpsIsToldPlainly() {
    val words = RoomLookCopy.problem(RoomLookProblem.NO_HTTPS)
    assertTrue(words, "http://" in words && "isn’t encrypted" in words && "https://" in words)
    assertTrue("certificate" in RoomLookCopy.problem(RoomLookProblem.CERTIFICATE))
    assertEquals(RoomLookProblem.entries.size, RoomLookProblem.entries.map(RoomLookCopy::problem).toSet().size)
  }

  private fun lines(target: RoomLookTarget = RoomLookFixtures.target, portal: String = "Hall", added: Boolean = false) =
      RoomLookCopy.cameraLines(target, portal, added)

  @Test fun theCameraLinesAreWhatThePushCameraReads() {
    val whole = Regex("camera:\n  - platform: push\n    name: \"Portal picture Hall [0-9a-f]{4}\"\n    webhook_id: ${RoomLookFixtures.HOOK}")
    assertTrue(lines(), whole.matches(lines()))
    assertEquals("the same entry, for a block that is there", lines(), "camera:\n" + lines(added = true))
  }

  @Test fun twoPortalsWithOneNameGetTwoCameras() {
    fun name(of: String) = of.lines().single { "name:" in it }
    val other = checkNotNull(RoomLookTarget.of("https://ha.example", "0".repeat(64)))
    assertFalse(name(lines()) == name(lines(other)))
    val mark = name(lines()).takeLast(5).dropLast(1)
    assertFalse("nothing of the secret id", RoomLookFixtures.HOOK.startsWith(mark))
    assertFalse("the name can't break out of its line", Regex("[\"\\\\#:]").containsMatchIn(
        name(lines(portal = "a\"\nb: \\ #c")).substringAfter("name: \"").dropLast(1)))
    assertTrue(name(lines(portal = "\n")), Regex(" {4}name: \"Portal picture [0-9a-f]{4}\"").matches(name(lines(portal = "\n"))))
  }

  /** Said at the switch, when pairing and in the feature's note, as a press over the screensaver takes longer and may be refused. */
  @Test fun theTextsSayWhatThePortalsScreensaverChanges() {
    listOf(RoomLookCopy.HELP, RoomLookCopy.CONNECT_HELP).forEach { assertTrue(it, it.endsWith(RoomLookCopy.WHERE)) }
    assertTrue("own screensaver" in FeatureRegistry.ROOM_PICTURE.note && "does nothing" in FeatureRegistry.ROOM_PICTURE.note)
    listOf(RoomLookCopy.WHERE, FeatureRegistry.ROOM_PICTURE.note).forEach {
      assertTrue("only what the Portal reports, not what the room is", "when the Portal reports nobody there" in it && "empty room" !in it)
    }
    assertFalse(android.app.Activity::class.java.isAssignableFrom(PhotoDreamService::class.java))
    val settings = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }.let { File(it, "RoomLookSettings.kt").readText() }
    assertTrue("LocalApprovedSettingsHelp provides RoomLookCopy.HELP" in settings)
  }

  @Test fun settingsSaysWhoCanAsk() = listOf(RoomLookCopy.CONNECT_HELP, RoomLookCopy.NO_PEOPLE, RoomLookCopy.TOKEN_USER).forEach {
    assertTrue(it, "Portals " in it && "sign in with" in it && "user" in it)
  }

  @Test fun theCountdownAndThePictureAreSpoken() {
    val spoken = ((5 downTo 1).map { RoomLookStep.Countdown(it) } + RoomLookStep.Taking).map { RoomLookCopy.spoken("A picture.", it) }
    assertEquals(listOf("A picture. 5", "4", "3", "2", "1", "Taking picture"), spoken)
    assertEquals("Camera covered or too dark", RoomLookCopy.spoken("A picture.", RoomLookStep.Ended(RoomLookEnd.CoveredOrDark)))
    val screens = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }.let { File(it, "RoomLookScreens.kt").readText() }
    assertTrue("liveRegion = LiveRegionMode.Polite; contentDescription = RoomLookCopy.spoken(title, step)" in screens)
  }

  @Test fun everyEndThatStaysUpSaysWhy() {
    val ends = listOf(RoomLookEnd.CoveredOrDark, RoomLookEnd.NoPicture, RoomLookEnd.Sent("3:42 PM"), RoomLookEnd.MaybeSent, RoomLookEnd.NotSent) + RoomLookRefusal.entries.map { RoomLookEnd.Refused(it) }
    ends.filter { !it.leavesAtOnce }.forEach { assertFalse(it.code, RoomLookCopy.end(it).isNullOrBlank()) }
  }
}
