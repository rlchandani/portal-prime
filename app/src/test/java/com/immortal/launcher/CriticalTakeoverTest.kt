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
    fun arrive() { hold = hold.offer("bell", "door", 1_000L); draw() }
    fun expire() { hold = hold.expire(1_000L); windows -= "card" }
    private fun draw() { windows -= "card"; if (!ScreenOwner.cardsWait() && hold.shown) windows += "card" }
    override fun stepAside() { windows -= "card" }
    override fun stepBack(context: android.content.Context) { if ("card" !in windows) draw() }
  }

  @Before @After fun clear() {
    ScreenOwner.cards = emptyList(); CriticalTakeover.set(null, false); AlarmRinging.dismissForTest(); RingNotes.clearAll()
    ScreenOwner.cards = household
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
