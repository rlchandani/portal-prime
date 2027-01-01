/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Overlay windows stack in the order they are added, so a card added after a smoke takeover would hide it. Every order
 * of a ring, a card and a critical alert starting and ending is played against a card that follows the shared rule.
 */
class CriticalTakeoverTest {
  private val device = AlarmTestDevice()
  private val household = ScreenOwner.cards

  private enum class Step { RING_ON, RING_OFF, CARD_ON, CARD_EXPIRES, CRITICAL_ON, CRITICAL_OFF }

  /** Windows from bottom to top, and one card with the overlays' own hold and gate. */
  private class Room : ScreenOwner.WaitingCard {
    val windows = mutableListOf<String>()
    var hold = OverlayHold<String>(hostUp = true)
    var now = 0L
    fun arrive() { hold = hold.offer("bell", "door", 1_000L, cameMs = now); if (ScreenOwner.cardsWait()) stepAside(); draw() }
    fun expire() { now = 1_000L; time() }
    /** The card's own timer. */
    fun time() { hold = hold.expire(now); if (hold.held == null) windows -= "card" }
    private fun draw() { windows -= "card"; if (!ScreenOwner.cardsWait() && hold.shown) windows += "card" }
    override fun stepAside() { windows -= "card"; hold = hold.waiting(ScreenOwner.callHasScreen()) }
    val late = mutableListOf<String>()
    override fun stepBack(context: android.content.Context) {
      val freed = hold.free(now)
      hold = freed.hold; late += freed.late
      if ("card" !in windows) draw()
    }
  }

  @Before @After fun clear() {
    ScreenOwner.cards = emptyList(); CriticalTakeover.set(null, false); AlarmRinging.dismissForTest(); RingNotes.clearAll()
    ScreenOwner.cards = household
    CallNow.flow.value = CallState()
  }

  private val incoming = ActiveCall("0123456789abcdef", CallContact("22222222-2222-2222-2222-222222222222", "Kitchen"),
      CallDirection.INCOMING, CallKind.CALL, true, CallPhase.RINGING, 0L, 0L, cameraOn = false)

  /** As [Calling] does it: the state first, then the cards. */
  private fun AlarmTestDevice.call(call: ActiveCall?) { CallNow.flow.value = CallState(call = call); ScreenOwner.callTurned(context) }

  @Test fun aCardWaitsWhileSomebodyCallsAndComesBackAfterwards() = device.use {
    val answered = incoming.copy(phase = CallPhase.CONNECTING)
    val dropIn = incoming.copy(kind = CallKind.DROP_IN, phase = CallPhase.COUNTDOWN)
    for ((ring, after) in listOf(incoming to answered, incoming to null, dropIn to null)) for (cardFirst in listOf(true, false)) {
      val at = "${ring.phase} then ${after?.phase}, card first: $cardFirst"
      val room = Room()
      ScreenOwner.cards = listOf(room)
      if (cardFirst) { room.arrive(); assertEquals(at, listOf("card"), room.windows) }
      call(ring)
      if (!cardFirst) room.arrive()
      assertTrue(at, ScreenOwner.cardsWait())
      assertEquals("$at: Answer can be reached", emptyList<String>(), room.windows)
      call(after)
      assertEquals("$at: the rest of its time", listOf("card"), room.windows)
      call(null)
    }
    assertEquals("no night, morning or idle state is applied", emptyList<String>(), effects)
  }

  @Test fun aCardWhoseTimeRanOutDuringTheRingIsStillSeen() = device.use {
    val room = Room()
    ScreenOwner.cards = listOf(room)
    call(incoming)
    room.arrive(); room.expire()
    call(null)
    assertEquals(listOf("card"), room.windows)
    room.now += OverlayHold.SEEN_MS - 1; room.time()
    assertEquals("15 s at least", listOf("card"), room.windows)
    call(incoming) // the next one right away
    room.now += 45_000L; room.time(); call(null)
    assertEquals("and again after a second call", listOf("card"), room.windows)
    room.now += OverlayHold.SEEN_MS; room.time()
    assertEquals(emptyList<String>(), room.windows)
  }

  @Test fun aCardThatWaitedLongerThanThreeMinutesIsToldAfterwards() = device.use {
    val room = Room()
    ScreenOwner.cards = listOf(room)
    call(incoming)
    room.arrive()
    room.now = OverlayHold.WAIT_MS + 1; room.time()
    call(null)
    assertEquals(emptyList<String>(), room.windows)
    assertEquals("as a note, once", listOf("door"), room.late)
    call(incoming); call(null)
    assertEquals(listOf("door"), room.late)
  }

  @Test fun anAlarmThatEndsUnderACallLeavesTheLinesToTheCallPage() = device.use {
    AlarmRinging.started(0, "Alarm")
    call(incoming)
    RingNotes.put(RingNotes.DOORBELL, "Someone’s at the door", 60_000L, onCall = "Doorbell at 7:42")
    AlarmRinging.dismissForTest(); ScreenOwner.ownerEnded(context, attended = true)
    assertEquals("Doorbell at 7:42", RingNotes.onCall(RingNotes.notes.value, CallNow.call)?.onCall)
    call(null)
    assertEquals(emptySet<String>(), RingNotes.notes.value.keys)
  }

  @Test fun theCallPageNamesWhatWaitsAndAFinishedTimerComesFirst() {
    val open = incoming.copy(kind = CallKind.DROP_IN, phase = CallPhase.LIVE, cameInByItself = true)
    fun line(call: ActiveCall?) = RingNotes.onCall(RingNotes.notes.value, call)
    assertEquals(null, line(open))
    RingNotes.put(RingNotes.timerKey("a"), "Timer done: Pasta", 60_000L, now = 0L, timerId = "a")
    RingNotes.put(RingNotes.DOORBELL, "Someone’s at the door", 60_000L, now = 0L, onCall = "Doorbell at 7:42")
    assertEquals("its Stop must be in reach", "a", line(open)?.timerId)
    RingNotes.clear(RingNotes.timerKey("a"))
    assertEquals("Doorbell at 7:42", line(open)?.onCall)
    assertEquals("nothing to stop, and no camera button", null, line(open)?.timerId)
    assertEquals("a call somebody took shows the cards themselves", null, line(open.copy(cameInByItself = false)))
  }

  @Test fun aCallThatAnsweredByItselfKeepsItsPageInSightToItsEnd() = device.use {
    val dropIn = incoming.copy(kind = CallKind.DROP_IN, phase = CallPhase.COUNTDOWN)
    val auto = incoming.copy(autoAnswerAtMs = 10_000L)
    val answered = mapOf(dropIn to dropIn.copy(phase = CallPhase.LIVE, cameInByItself = true), auto to auto.copy(phase = CallPhase.LIVE, autoAnswered = true))
    for ((ring, live) in answered) {
      val at = "${ring.kind}"
      val room = Room()
      ScreenOwner.cards = listOf(room)
      call(ring); call(live)
      room.arrive()
      assertEquals("$at: the open camera is not covered", emptyList<String>(), room.windows)
      room.now = 100_000L; room.time(); call(null)
      assertEquals("$at: then the card", listOf("card"), room.windows)
    }
  }

  @Test fun ourOwnCallOutAndARunningCallLeaveTheCards() {
    for (call in listOf(incoming.copy(kind = CallKind.DROP_IN, phase = CallPhase.LIVE), // somebody took this drop-inincoming.copy(direction = CallDirection.OUTGOING), incoming.copy(phase = CallPhase.LIVE),
        incoming.copy(direction = CallDirection.OUTGOING, kind = CallKind.DROP_IN, phase = CallPhase.LIVE), null)) {
      CallNow.flow.value = CallState(call = call)
      assertFalse("${call?.phase}", ScreenOwner.cardsWait())
    }
  }

  @Test fun aCallThatEndsUnderAnAlarmOrAlertLeavesTheCardsToIt() = device.use {
    val room = Room()
    ScreenOwner.cards = listOf(room)
    AlarmRinging.started(0, "Alarm"); ScreenOwner.makeWay(context)
    room.arrive()
    RingNotes.put(RingNotes.DOORBELL, "Someone’s at the door", 60_000L)
    call(incoming); call(null)
    assertEquals(emptyList<String>(), room.windows)
    assertEquals("its line stays on the ring page", setOf(RingNotes.DOORBELL), RingNotes.notes.value.keys)
    AlarmRinging.dismissForTest(); CriticalTakeover.set(context, true)
    call(incoming); call(null)
    assertEquals(emptyList<String>(), room.windows)
  }

  /** [Calling] needs a running Looper, so its order is read from the source; the emulator check covers the rest. */
  @Test fun theCardsLeaveBeforeTheCallPageOpens() {
    val source = listOf(java.io.File("src/main/java/com/immortal/launcher"), java.io.File("app/src/main/java/com/immortal/launcher"))
        .first { it.exists() }.resolve("Calling.kt").readText().substringAfter("fun dispatch(").substringBefore("\n  }\n")
    val cards = source.indexOf("app?.let(ScreenOwner::callTurned)")
    assertTrue(cards >= 0 && cards < source.indexOf("step.effects.forEach(::perform)"))
  }

  @Test fun theCriticalAlertIsOnTopWhateverTheOrder() = device.use {
    val orders = orders(Step.entries.toList()).filter { o ->
      o.indexOf(Step.RING_ON) < o.indexOf(Step.RING_OFF) && o.indexOf(Step.CARD_ON) < o.indexOf(Step.CARD_EXPIRES) &&
          o.indexOf(Step.CRITICAL_ON) < o.indexOf(Step.CRITICAL_OFF)
    }
    assertEquals(90, orders.size)
    orders.forEach { order -> play(order) }
  }

  private fun AlarmTestDevice.play(order: List<Step>) {
    val room = Room()
    ScreenOwner.cards = listOf(room)
    var ringing = false; var critical = false; var due = false
    order.forEachIndexed { i, step ->
      when (step) {
        Step.RING_ON -> { AlarmRinging.started(0, "Alarm"); ScreenOwner.makeWay(context); ringing = true }
        Step.RING_OFF -> { AlarmRinging.dismissForTest(); ScreenOwner.ownerEnded(context, attended = true); ringing = false }
        Step.CARD_ON -> { room.arrive(); due = true }
        Step.CARD_EXPIRES -> { room.expire(); due = false }
        Step.CRITICAL_ON -> { CriticalTakeover.set(context, true); room.windows += "critical"; critical = true }
        // As ControlCenterBanners does it: the hold is cleared, then the window goes.
        Step.CRITICAL_OFF -> { CriticalTakeover.set(context, false); room.windows -= "critical"; critical = false }
      }
      val at = "${order.take(i + 1)} -> ${room.windows}"
      if (critical) assertEquals(at, "critical", room.windows.last())
      assertEquals(at, due && !ringing && !critical, "card" in room.windows)
    }
  }

  private fun <T> orders(items: List<T>): List<List<T>> =
      if (items.isEmpty()) listOf(emptyList()) else items.flatMap { first -> orders(items - first).map { listOf(first) + it } }

  @Test fun nothingElseOpensOverACriticalAlert() = device.use {
    ScreenOwner.cards = emptyList()
    CriticalTakeover.set(context, true)
    assertEquals(ScreenOwner.Owner.CRITICAL, ScreenOwner.current())
    assertTrue(RoutineScheduler.busy(context))
    RoutineScheduler.launch(context)
    assertTrue(effects.isEmpty())
    var opened = false
    assertFalse(PinnedAppScreensaver.selectFrame { opened = true; true }.getBoolean("ok"))
    assertFalse(opened)
    assertEquals("it is no wake-up: timers may still turn the screen off", null, ScreenOwner.waking())
    CriticalTakeover.set(context, false)
    assertFalse(RoutineScheduler.busy(context))
  }

  @Test fun theCriticalAlertOutranksARingingAlarm() = device.use {
    ScreenOwner.cards = emptyList()
    AlarmRinging.started(0, "Alarm")
    CriticalTakeover.set(context, true)
    assertEquals(ScreenOwner.Owner.CRITICAL, ScreenOwner.interrupting())
    CriticalTakeover.set(context, false)
    assertEquals(ScreenOwner.Owner.ALARM, ScreenOwner.interrupting())
  }

  @Test fun aSharedLinkBecomesANoteInsteadOfOpeningOverAnAlarmOrAlert() {
    assertTrue(SharedLinkRule.opensNow(quiet = false, owner = null))
    assertFalse(SharedLinkRule.opensNow(quiet = true, owner = null))
    for (owner in listOf(ScreenOwner.Owner.ALARM, ScreenOwner.Owner.WAKE_LIGHT, ScreenOwner.Owner.CRITICAL))
      assertFalse("$owner", SharedLinkRule.opensNow(quiet = false, owner = owner))
  }

  @Test fun theAlarmNeverPlaysAboveTheChosenLevelWhileACallLiftsTheStream() {
    val share = AnnouncementVolume.share(chosen = 3, max = 7, chosenDb = -20f, maxDb = 0f)
    assertEquals(0.1f, share, 0.001f)
    for (since in listOf(0L, 30_000L, 60_000L, 600_000L)) for (ducked in listOf(false, true))
      assertTrue(AlarmSound.level(since, ducked, share) <= share)
    assertEquals("back to the chosen level", 1f, AlarmSound.level(60_000L, ducked = false, share = 1f), 0f)
    assertEquals(1f, AnnouncementVolume.share(7, 7, 0f, 0f), 0f)
    assertEquals(0f, AnnouncementVolume.share(0, 7, Float.NEGATIVE_INFINITY, 0f), 0f)
    assertTrue("no dB values: quieter, not louder", AnnouncementVolume.share(3, 7, null, null) < 3f / 7f)
  }

  @Test fun aSecondCallStillMeasuresFromThePersonsLevel() {
    var level = 3
    val volume = AnnouncementVolume(object : AnnouncementVolume.Audio {
      override fun get(stream: Int) = level
      override fun max(stream: Int) = 7
      override fun set(stream: Int, index: Int) { level = index }
      override fun db(stream: Int, index: Int) = (index - 7) * 5f
    })
    val first = volume.chosenShare(4)
    volume.boost(4)
    assertEquals(7, level)
    assertEquals(first, volume.chosenShare(4), 0f)
    volume.restore()
    assertEquals(3, level)
  }
}
