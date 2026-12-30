/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import com.immortal.launcher.HaDashboardGuard.Verdict
import com.immortal.launcher.HaDashboardSession.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HaDashboardGuardTest {
  private val asks = ControlCenterConfig.Settings()
  private val kids = asks.copy(portalMode = ControlCenterConfig.MODE_KIDS)

  private fun lock(state: String) = haDetail("lock.front", state = state, name = "Front door")
  private fun garage(state: String) = haDetail("cover.big_door", state = state, cls = "garage", name = "Big door")
  private fun blind(state: String) = haDetail("cover.blind", state = state, cls = "blind", name = "Blind")

  private fun tap(d: HaDashboardApi.Detail, s: ControlCenterConfig.Settings = asks) =
      HaDashboardGuard.decide(Action.Tap(d), haHouse(haArea("hall", d)), s)

  private fun title(v: Verdict) = (v as Verdict.Ask).question.title
  private fun sends(d: HaDashboardApi.Detail, v: Verdict) = assertEquals(Verdict.Send(Action.Tap(d)), v)

  @Test fun `unlocking asks, unless the household switched the question off`() {
    val asked = (tap(lock("locked")) as Verdict.Ask).question
    assertEquals("Unlock Front door?", asked.title)
    assertEquals("Unlock", asked.confirm)
    assertEquals("Unlock Front door?", title(tap(lock("locked"), asks.copy(askGarage = false))))
    sends(lock("locked"), tap(lock("locked"), asks.copy(askUnlock = false)))
  }

  @Test fun `locking never asks, and a jammed lock is locked`() {
    listOf("unlocked", "open", "jammed").forEach { state ->
      sends(lock(state), tap(lock(state)))
      assertEquals("lock", HaEntityLook.tapService(lock(state)).service)
    }
  }

  @Test fun `unknown and unavailable things take no tap, whatever the settings`() {
    val off = asks.copy(askUnlock = false, askGarage = false)
    listOf("unknown", "unavailable", "").forEach { state ->
      listOf(lock(state), garage(state), blind(state), haDetail("light.a", state = state)).forEach {
        assertTrue("${it.entityId} '$state'", tap(it, off) is Verdict.Refuse)
      }
    }
    // Reachable when it was drawn, not any more.
    val house = haHouse(haArea("hall", lock("unavailable")))
    assertTrue(HaDashboardGuard.decide(Action.Tap(lock("locked")), house, off) is Verdict.Refuse)
    assertTrue(HaDashboardGuard.decide(Action.Tap(lock("locked")), null, off) is Verdict.Refuse)
  }

  @Test fun `the garage asks both ways, an ordinary blind never`() {
    assertEquals("Open Big door?", title(tap(garage("closed"))))
    assertEquals("Close Big door?", title(tap(garage("open"))))
    assertEquals("Open Big door?", title(tap(garage("closed"), asks.copy(askUnlock = false))))
    listOf("open", "closed").forEach { state ->
      sends(garage(state), tap(garage(state), asks.copy(askGarage = false)))
      sends(blind(state), tap(blind(state)))
    }
  }

  @Test fun `a cover without a class asks when it is called a garage or a gate`() {
    assertEquals("Open Garage door?", title(tap(haDetail("cover.a", state = "closed", name = "Garage door"))))
    assertEquals("Open Side?", title(tap(haDetail("cover.side_gate", state = "closed", name = "Side"))))
    val other = haDetail("cover.navigate", state = "closed")
    sends(other, tap(other))
    val blind = haDetail("cover.garage_blind", state = "closed", cls = "blind")
    sends(blind, tap(blind))
  }

  @Test fun `opening the car always asks, closing it does not`() {
    val relaxed = asks.copy(askUnlock = false, askGarage = false)
    val trunk = haDetail("cover.car_trunk", state = "closed")
    assertEquals("Open the frunk?", title(tap(haDetail("cover.car_frunk", state = "closed"), relaxed)))
    assertEquals("Open the trunk?", title(tap(trunk, relaxed)))
    sends(trunk.copy(state = "open"), tap(trunk.copy(state = "open"), relaxed))
    assertTrue(tap(trunk, kids) is Verdict.Refuse)
  }

  @Test fun `the water main asks as a tile and inside All off`() {
    val valve = haDetail("switch.water_main", state = "on", name = "Water")
    val lamp = haDetail("light.lamp")
    assertEquals("Turn off Water?", title(tap(valve)))
    assertEquals("Turn on Water?", title(tap(valve.copy(state = "off"))))
    sends(valve, tap(valve, asks.copy(askValve = false)))
    val plain = Action.AllOff("Cellar", listOf(lamp))
    val mixed = Action.AllOff("Cellar", listOf(lamp, valve))
    val house = haHouse(haArea("cellar", lamp, valve))
    assertEquals(Verdict.Send(plain), HaDashboardGuard.decide(plain, house, asks))
    val asked = (HaDashboardGuard.decide(mixed, house, asks) as Verdict.Ask).question
    assertEquals("Turn off everything in Cellar?", asked.title)
    assertEquals("That includes Water.", asked.text)
    assertEquals(Verdict.Send(plain), HaDashboardGuard.decide(mixed, house, kids))
  }

  @Test fun `a scene that sounds like a door or the alarm asks, others run`() {
    val movie = Action.Scene("scene.movie", "Movie")
    assertEquals(Verdict.Send(movie), HaDashboardGuard.decide(movie, haHouse(), asks))
    assertEquals("Run Unlock all?", title(HaDashboardGuard.decide(Action.Scene("scene.x", "Unlock all"), haHouse(), asks)))
  }

  @Test fun `lamps, dimmers and thermostats go at once`() {
    val lamp = haDetail("light.lamp", bri = 40)
    val heat = haDetail("climate.c", state = "heat", target = 20f)
    val house = haHouse(haArea("hall", lamp, heat))
    listOf(Action.Tap(lamp), Action.Dim(lamp, 10), Action.Temp(heat, 21f)).forEach {
      assertEquals(Verdict.Send(it), HaDashboardGuard.decide(it, house, asks))
    }
    val held = kids.copy(kidsLockThermostat = true)
    assertTrue(HaDashboardGuard.decide(Action.Temp(heat, 21f), house, held) is Verdict.Refuse)
  }

  @Test fun `kids mode has no tile for locks and garage, and refuses a tap already on its way`() {
    val lamp = haDetail("light.lamp")
    val house = haHouse(haArea("hall", lock("locked"), garage("closed"), blind("open"), lamp))
    val now = 1_000_000L
    fun shown(s: ControlCenterConfig.Settings) =
        haDashboardView(HaDashboardState.Ready(house, now), HaDashboardSession(), now, true, s).roomDetails.map { it.entityId }
    assertEquals(listOf("lock.front", "cover.big_door", "cover.blind", "light.lamp"), shown(asks))
    assertEquals(listOf("cover.blind", "light.lamp"), shown(kids))
    assertEquals(listOf("lock.front", "cover.blind", "light.lamp"), shown(kids.copy(kidsHideLocks = false)))
    assertEquals(listOf("cover.big_door", "cover.blind", "light.lamp"), shown(kids.copy(kidsHideGarage = false)))
    assertTrue(tap(lock("locked"), kids.copy(askUnlock = false)) is Verdict.Refuse)
    assertEquals("Unlock Front door?", title(tap(lock("locked"), kids.copy(kidsHideLocks = false))))
  }

  // --- the gate: nothing leaves while the question is open ---------------------------------

  private inner class Page(var settings: ControlCenterConfig.Settings = asks, d: HaDashboardApi.Detail = lock("locked")) {
    var house: HaDashboardApi.House? = haHouse(haArea("hall", d))
    var now = 10_000L
    val sent = mutableListOf<Action>()
    val refused = mutableListOf<String>()
    val action = Action.Tap(d)
    val gate = HaDashboardGate({ settings }, { house }, { now }, { sent += it }, { refused += it })
    fun ask(): HaDashboardGuard.Question {
      gate.request(action)
      now += HaDashboardGate.DOUBLE_TAP_MS
      return requireNotNull(gate.question)
    }
  }

  @Test fun `Cancel sends nothing, Unlock sends exactly one`() {
    val p = Page()
    p.ask()
    assertEquals(emptyList<Action>(), p.sent)
    p.gate.cancel()
    assertNull(p.gate.question)
    assertEquals(emptyList<Action>(), p.sent)
    val q = p.ask()
    p.gate.confirm(q)
    p.gate.confirm(q)
    assertEquals(listOf<Action>(p.action), p.sent)
    assertNull(p.gate.question)
  }

  @Test fun `a double tap on the tile does not answer the question`() {
    val p = Page()
    p.gate.request(p.action)
    val q = requireNotNull(p.gate.question)
    p.now += HaDashboardGate.DOUBLE_TAP_MS - 1
    p.gate.confirm(q)
    p.gate.cancel()
    assertNotNull(p.gate.question)
    assertEquals(emptyList<Action>(), p.sent)
  }

  @Test fun `turning or sleeping closes it and a late yes counts for nothing`() {
    val p = Page()
    val q = p.ask()
    p.gate.dismiss()
    p.gate.confirm(q)
    assertEquals(emptyList<Action>(), p.sent)
  }

  @Test fun `asking again after a failure asks again`() {
    val p = Page()
    p.gate.confirm(p.ask())
    p.gate.request(p.action)
    assertNotNull(p.gate.question)
    assertEquals(1, p.sent.size)
  }

  @Test fun `kids mode or a lost lock while the question is open stops it`() {
    val p = Page()
    val q = p.ask()
    p.settings = kids
    p.gate.confirm(q)
    assertEquals(emptyList<Action>(), p.sent)
    assertEquals(1, p.refused.size)
    val lost = Page()
    lost.ask()
    lost.gate.recheck()
    assertNotNull(lost.gate.question)
    lost.house = haHouse(haArea("hall", lock("unavailable")))
    lost.gate.recheck()
    assertNull(lost.gate.question)
  }

  @Test fun `with the question switched off one tap is enough`() {
    val p = Page(asks.copy(askUnlock = false))
    p.gate.request(p.action)
    assertEquals(listOf<Action>(p.action), p.sent)
    assertNull(p.gate.question)
  }
}
