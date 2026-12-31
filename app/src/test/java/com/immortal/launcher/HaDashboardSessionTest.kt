/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import com.immortal.launcher.HaDashboardSession.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HaDashboardSessionTest {
  private val lamp = haDetail("switch.lamp", state = "off", name = "Lamp")
  private val house = haHouse(haArea("living", lamp), haArea("kitchen", haDetail("light.k")))

  @Test fun `the first room is chosen until one is picked, a vanished room falls back`() {
    val s = HaDashboardSession()
    assertEquals("living", s.room(house)?.id)
    assertEquals("kitchen", s.select("kitchen").room(house)?.id)
    assertEquals("living", s.select("gone").room(house)?.id)
    assertNull(s.room(haHouse()))
  }

  @Test fun `a tap shows at once and survives a fetch while in flight`() {
    val s = HaDashboardSession().begin(Action.Tap(lamp))
    assertEquals("on", s.effective(listOf(lamp)).single().state)
    assertEquals("on", s.fetched().effective(listOf(lamp)).single().state)
  }

  @Test fun `after success the next fetch answers for the tile`() {
    val s = HaDashboardSession().begin(Action.Tap(lamp)).succeeded(Action.Tap(lamp), serial = 1)
    assertEquals("on", s.effective(listOf(lamp)).single().state)
    assertNull(s.toast)
    assertEquals(emptyMap<String, HaDashboardApi.Detail>(), s.fetched().overrides)
  }

  @Test fun `a refused call reverts, rings the tile and offers Try again`() {
    val action = Action.Tap(lamp)
    val s = HaDashboardSession().begin(action).failed(action, serial = 7)
    assertEquals("off", s.effective(listOf(lamp)).single().state)
    assertEquals(setOf("switch.lamp"), s.failedIds)
    assertEquals("Couldn't change Lamp · Home Assistant didn't answer", s.toast?.text)
    assertEquals(action, s.toast?.retry)
    val dismissed = s.dismissToast(7)
    assertNull(dismissed.toast)
    assertEquals(emptySet<String>(), dismissed.failedIds)
    assertEquals(s, s.dismissToast(6)) // an older toast's timer doesn't clear a newer one
  }

  @Test fun `a refusal is called one`() {
    val lock = Action.Tap(haDetail("lock.front", state = "locked", name = "Front door"))
    val s = HaDashboardSession().begin(lock).failed(lock, serial = 1, refused = true)
    assertEquals("Couldn't change Front door · Home Assistant refused", s.toast?.text)
    assertEquals(lock, s.toast?.retry)
  }

  @Test fun `without a reply the tile stays, nothing offers a repeat, the next read decides`() {
    val door = haDetail("cover.big_door", state = "closed", cls = "garage", name = "Big door")
    val s = HaDashboardSession().begin(Action.Tap(door)).unanswered(Action.Tap(door), serial = 5)
    assertEquals("open", s.effective(listOf(door)).single().state)
    assertEquals("No answer · check Big door", s.toast?.text)
    assertNull(s.toast?.retry)
    assertEquals(emptySet<String>(), s.failedIds)
    assertEquals("closed", s.fetched().effective(listOf(door)).single().state)
    // That read failed as well: what was last known, not the guess. Other tiles keep theirs.
    val both = s.begin(Action.Tap(lamp)).unread()
    assertEquals(listOf("closed", "on"), both.effective(listOf(door, lamp)).map { it.state })
    // Tapped again meanwhile: the new tap is no longer in doubt.
    assertEquals("open", s.begin(Action.Tap(door)).unread().effective(listOf(door)).single().state)
  }

  @Test fun `scenes and all-off confirm with a toast`() {
    val scene = Action.Scene("scene.night", "Night")
    val s = HaDashboardSession().begin(scene)
    assertEquals("scene.night", s.firedScene)
    assertEquals("Night scene on", s.succeeded(scene, 2).toast?.text)
    assertNull(s.failed(scene, 3).firedScene)
    val lit = listOf(haDetail("light.a"), haDetail("switch.b"))
    val off = Action.AllOff("Kitchen", lit)
    val after = HaDashboardSession().begin(off)
    assertTrue(after.effective(lit).all { it.state == "off" })
    assertEquals("Everything in Kitchen is off", after.succeeded(off, 4).toast?.text)
  }

  // --- "All off", device by device -----------------------------------------------------------

  private val three = listOf(haDetail("light.a"), haDetail("switch.b"), haDetail("light.c"))
  private val allOff = Action.AllOff("Kitchen", three)

  private fun after(action: Action.AllOff, vararg replies: HaReply, once: Boolean = false) =
      HaDashboardSession().begin(action).answered(action, replies.toList(), serial = 1, once = once)
  private fun HaDashboardSession.states() = effective(three).map { it.state }

  @Test fun `all off and none failed`() {
    val s = after(allOff, HaReply.DONE, HaReply.DONE, HaReply.DONE)
    assertEquals(listOf("off", "off", "off"), s.states())
    assertEquals("Everything in Kitchen is off", s.toast?.text)
    assertNull(s.toast?.retry)
    assertEquals(emptySet<String>(), s.pending)
  }

  @Test fun `all off and one failed - the others stay off, Try again sends only that one`() {
    val s = after(allOff, HaReply.DONE, HaReply.REFUSED, HaReply.DONE)
    assertEquals(listOf("off", "on", "off"), s.states())
    assertEquals("1 of 3 didn't switch off", s.toast?.text)
    assertEquals(setOf("switch.b"), s.failedIds)
    assertEquals(emptySet<String>(), s.pending)
    val again = s.toast?.retry as Action.AllOff
    assertEquals(listOf(three[1]), again.details)
    // The second try counts against the whole room, and claims only what it did.
    val twice = s.begin(again).answered(again, listOf(HaReply.REFUSED), serial = 2, once = false)
    assertEquals("1 of 3 didn't switch off", twice.toast?.text)
    assertEquals(again, twice.toast?.retry)
    val done = s.begin(again).answered(again, listOf(HaReply.DONE), serial = 2, once = false)
    assertEquals(listOf("off", "off", "off"), done.states())
    assertEquals("1 more in Kitchen is off", done.toast?.text)
    assertEquals(emptySet<String>(), done.failedIds)
  }

  @Test fun `all off and all failed - everything goes back, every tile is ringed, all are tried again`() {
    val s = after(allOff, HaReply.REFUSED, HaReply.REFUSED, HaReply.REFUSED)
    assertEquals(listOf("on", "on", "on"), s.states())
    assertEquals("Couldn't change Kitchen · Home Assistant didn't answer", s.toast?.text)
    assertEquals(three.map { it.entityId }.toSet(), s.failedIds)
    assertEquals(allOff, s.toast?.retry)
  }

  @Test fun `all off that was asked - a lost reply is no failure and is never sent again`() {
    val mixed = after(allOff, HaReply.DONE, HaReply.REFUSED, HaReply.LOST, once = true)
    assertEquals(listOf("off", "on", "off"), mixed.states())
    assertEquals("1 of 3 didn't switch off · no answer from 1", mixed.toast?.text)
    assertEquals(listOf(three[1]), (mixed.toast?.retry as Action.AllOff).details)
    assertEquals(setOf("light.c"), mixed.unsure)
    assertEquals(listOf("off", "on", "on"), mixed.unread().states()) // the next read failed: no guess
    val lost = after(allOff, HaReply.DONE, HaReply.LOST, HaReply.DONE, once = true)
    assertEquals("No answer from 1 of 3 · check Kitchen", lost.toast?.text)
    assertNull(lost.toast?.retry)
    assertEquals(emptySet<String>(), lost.failedIds)
    val none = after(allOff, HaReply.LOST, HaReply.LOST, HaReply.LOST, once = true)
    assertEquals("No answer · check Kitchen", none.toast?.text)
    assertNull(none.toast?.retry)
  }

  @Test fun `a single thing keeps its three outcomes`() {
    val tap = Action.Tap(lamp)
    val s = HaDashboardSession().begin(tap)
    assertEquals(s.succeeded(tap, 1), s.answered(tap, listOf(HaReply.DONE), 1, once = true))
    assertEquals(s.failed(tap, 1, refused = true), s.answered(tap, listOf(HaReply.REFUSED), 1, once = true))
    assertEquals(s.failed(tap, 1), s.answered(tap, listOf(HaReply.REFUSED), 1, once = false))
    assertEquals(s.unanswered(tap, 1), s.answered(tap, listOf(HaReply.LOST), 1, once = true))
  }

  @Test fun `offline refuses with a reason and changes nothing`() {
    val s = HaDashboardSession()
    assertEquals("Offline · can't change Lamp right now", s.refusedOffline(Action.Tap(lamp), 1).toast?.text)
    assertEquals("Offline · scenes run when Home Assistant is back", s.refusedOffline(Action.Scene("scene.x", "X"), 1).toast?.text)
    assertEquals("Offline · thermostat paused", s.refusedOffline(Action.Temp(haDetail("climate.c"), 21f), 1).toast?.text)
    assertEquals("Offline · dimmer paused", s.refusedOffline(Action.Dim(haDetail("light.d", bri = 4), 50), 1).toast?.text)
    assertEquals(emptyMap<String, HaDashboardApi.Detail>(), s.refusedOffline(Action.Tap(lamp), 1).overrides)
  }

  @Test fun `dimmer and thermostat show their new values`() {
    val light = haDetail("light.d", bri = 20)
    assertEquals(80, HaDashboardSession().begin(Action.Dim(light, 80)).effective(listOf(light)).single().brightnessPct)
    val c = haDetail("climate.c", state = "heat", target = 21f)
    assertEquals(21.5f, HaDashboardSession().begin(Action.Temp(c, 21.5f)).effective(listOf(c)).single().targetTemp)
  }

  @Test fun `Show more stays open in its room and is closed after another one`() {
    val s = HaDashboardSession().showAll("living") // the first room, never chosen by a tap
    assertEquals("living", s.fetched().openRoom)
    assertEquals("living", s.select("living").openRoom)
    assertNull(s.select("kitchen").openRoom)
    assertNull(s.select("kitchen").select("living").openRoom)
  }

  @Test fun `history is remembered per entity`() {
    assertEquals(listOf(1f, 2f), HaDashboardSession().withHistory("sensor.t", listOf(1f, 2f)).history["sensor.t"])
  }
}
