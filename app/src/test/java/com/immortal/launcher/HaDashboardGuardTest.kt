/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import com.immortal.launcher.HaDashboardGuard.Verdict
import com.immortal.launcher.HaDashboardSession.Action
import com.immortal.launcher.HaEntityLook.Service
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

  private fun decide(a: Action, house: HaDashboardApi.House?, s: ControlCenterConfig.Settings, seen: Set<String> = emptySet(),
      car: CcTeslaIds = CcTeslaIds.NONE, approved: Set<String> = emptySet()) =
      HaDashboardGuard.decide(a, house, HaDashboardGuard.Rules(s, seen, car, approved))

  private fun tap(d: HaDashboardApi.Detail, s: ControlCenterConfig.Settings = asks, car: CcTeslaIds = CcTeslaIds.NONE) =
      decide(Action.Tap(d), haHouse(haArea("hall", d)), s, car = car)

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

  @Test fun `unavailable things take no tap, whatever the settings`() {
    val off = asks.copy(askUnlock = false, askGarage = false)
    listOf("unavailable", "").forEach { state ->
      listOf(lock(state), garage(state), blind(state), haDetail("light.a", state = state)).forEach {
        assertTrue("${it.entityId} '$state'", tap(it, off) is Verdict.Refuse)
        assertFalse(HaDashboardGuard.takesTap(it))
      }
    }
    // Reachable when it was drawn, not any more.
    val house = haHouse(haArea("hall", lock("unavailable")))
    assertTrue(decide(Action.Tap(lock("locked")), house, off) is Verdict.Refuse)
    assertTrue(decide(Action.Tap(lock("locked")), null, off) is Verdict.Refuse)
  }

  @Test fun `in state unknown only doors, locks and the water take no tap`() {
    val off = asks.copy(askUnlock = false, askGarage = false, askValve = false)
    val gate = haDetail("cover.gate", state = "unknown")
    val frunk = haDetail("cover.car_frunk", state = "unknown")
    listOf(lock("unknown"), garage("unknown"), gate, frunk, haDetail("switch.water_main", state = "unknown")).forEach {
      assertTrue(it.entityId, tap(it, off) is Verdict.Refuse)
      assertFalse(it.entityId, HaDashboardGuard.takesTap(it))
    }
    listOf(blind("unknown"), haDetail("light.a", state = "unknown"), haDetail("switch.b", state = "unknown")).forEach {
      sends(it, tap(it))
      assertTrue(it.entityId, HaDashboardGuard.takesTap(it))
    }
    val heat = haDetail("climate.c", state = "unknown", target = 20f)
    val warmer = Action.Temp(heat, 21f)
    assertEquals(Verdict.Send(warmer), decide(warmer, haHouse(haArea("hall", heat)), asks))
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
    assertEquals("Open Garagentor?", title(tap(haDetail("cover.tor", state = "closed", name = "Garagentor"))))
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
    // Home Assistant files the car's trunk as a door: the house's question isn't asked for it.
    val filed = haDetail("cover.car_trunk", state = "open", cls = "door")
    sends(filed, tap(filed))
    assertTrue(tap(trunk, kids) is Verdict.Refuse)
  }

  @Test fun `the car is known by Control Center's mapping, whatever its things are called`() {
    val relaxed = asks.copy(askUnlock = false, askGarage = false)
    val car = CcTeslaIds(name = "Bolt", car = mapOf(CcCarRole.LOCK to "lock.bolt", CcCarRole.TRUNK to "cover.bolt_rear",
        CcCarRole.CHARGE_SWITCH to "switch.bolt"))
    val doors = haDetail("lock.bolt", state = "locked", name = "Doors")
    val rear = haDetail("cover.bolt_rear", state = "closed")
    val charge = haDetail("switch.bolt")
    assertEquals("Unlock Bolt?", title(tap(doors, relaxed, car)))
    assertEquals("Open the trunk?", title(tap(rear, relaxed, car)))
    sends(doors, tap(doors, relaxed)) // not known as a car: the house's own setting counts
    sends(doors.copy(state = "unlocked"), tap(doors.copy(state = "unlocked"), relaxed, car))
    sends(charge, tap(charge, relaxed, car))
    assertTrue(tap(doors.copy(state = "unlocked"), kids.copy(kidsHideLocks = false), car) is Verdict.Refuse)
    assertTrue(tap(charge, kids, car) is Verdict.Refuse)
    assertTrue(tap(rear.copy(state = "unknown"), relaxed, car) is Verdict.Refuse)
    // Mapping not there yet: whole words of the id or the name.
    listOf("Family car", "My vehicle", "Model 3", "model_y doors", "Tesla").forEach {
      assertEquals(it, "Unlock the car?", title(tap(haDetail("lock.x1", state = "locked", name = it), relaxed)))
    }
    listOf("lock.mytesla", "lock.tesla2_doors").forEach {
      assertEquals(it, "Unlock the car?", title(tap(haDetail(it, state = "locked", name = "Doors"), relaxed)))
    }
    // A second car, which the mapping doesn't have, doesn't get the first one's name.
    assertEquals("Unlock the car?", title(tap(haDetail("lock.tesla_two", state = "locked"), relaxed, car)))
    listOf("Card reader", "Cargo room", "Carport", "Model 5").forEach {
      val other = haDetail("lock.x1", state = "locked", name = it)
      sends(other, tap(other, relaxed))
    }
    assertEquals("Unlock the car?", title(tap(haDetail("lock.tesla_doors", state = "locked"), relaxed)))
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
    assertEquals(Verdict.Send(plain), decide(plain, house, asks))
    val asked = (decide(mixed, house, asks) as Verdict.Ask).question
    assertEquals("Turn off everything in Cellar?", asked.title)
    assertEquals("That includes Water.", asked.text)
    assertEquals(Verdict.Send(plain), decide(mixed, house, kids))
  }

  @Test fun `a switch, helper or button that drives a door asks as its tile, in All off and in a scene`() {
    val gate = haDetail("input_boolean.relay", state = "off", name = "Gate")
    val button = haDetail("button.relay", state = "unknown", name = "Garage door")
    val light = haDetail("switch.front_door", state = "on", name = "Front door light")
    val asked = (tap(gate) as Verdict.Ask).question
    assertEquals("Turn on Gate?", asked.title)
    assertEquals("It opens or closes a door. Check the doorway is clear.", asked.text)
    assertEquals(Service("input_boolean", "turn_on"), HaEntityLook.tapService(gate))
    assertEquals("Press Garage door?", title(tap(button)))
    sends(gate, tap(gate, asks.copy(askGarage = false)))
    assertTrue(HaDashboardGuard.once(Action.Tap(gate), asked = false))
    assertTrue(tap(gate, kids) is Verdict.Refuse)
    sends(light, tap(light))
    sends(light, tap(light, kids))
    val house = haHouse(haArea("hall", gate, light))
    assertEquals("That includes Gate.", text(decide(Action.AllOff("Hall", listOf(gate, light)), house, asks)))
    assertEquals("This also opens or closes Gate.", text(decide(scene("Quiet", gate.entityId), house, asks, setOf("scene.x"))))
    val quiet = scene("Quiet", light.entityId)
    assertEquals(Verdict.Send(quiet), decide(quiet, house, asks, setOf("scene.x")))
  }

  private val opener = haDetail("switch.relay", name = "Garage door")
  private val lamp = haDetail("switch.lamp", name = "Lamp")
  private fun group(id: String, vararg members: String) = haDetail("switch.$id", name = id).copy(members = members.toList())

  @Test fun `a switch group with a door in it asks as its tile, in All off and in a scene`() {
    val seen = setOf("scene.x")
    val direct = group("all", lamp.entityId, opener.entityId)
    val inner = group("inner", opener.entityId, "switch.outer")
    val outer = group("outer", lamp.entityId, inner.entityId)
    listOf(direct, outer).forEach { g ->
      val house = haHouse(haArea("hall", g, lamp), haArea("garage", opener, inner))
      val off = Action.AllOff("Hall", listOf(lamp, g))
      val asked = (decide(Action.Tap(g), house, asks) as Verdict.Ask).question
      assertEquals("Turn off ${g.friendlyName}?", asked.title)
      assertEquals("This also opens or closes Garage door.", asked.text)
      assertEquals("That includes ${g.friendlyName}.", text(decide(off, house, asks)))
      assertEquals("This also opens or closes Garage door.", text(decide(scene("Quiet", g.entityId), house, asks, seen)))
      assertTrue(decide(Action.Tap(g), house, kids) is Verdict.Refuse)
      assertTrue(decide(scene("Quiet", g.entityId), house, kids, seen) is Verdict.Refuse)
      assertEquals(Verdict.Send(off.copy(details = listOf(lamp))), decide(off, house, kids))
      assertTrue(decide(Action.AllOff("Hall", listOf(g)), house, kids) is Verdict.Refuse)
      assertEquals(listOf(lamp), HaDashboardGuard.visible(house, kids).areas.first().details)
    }
  }

  @Test fun `a switch group of lamps is one tap, one with a member nobody knows asks`() {
    val seen = setOf("scene.x")
    val lamps = group("all", lamp.entityId)
    val house = haHouse(haArea("hall", lamps, lamp))
    listOf(asks, kids).forEach { s ->
      listOf(Action.Tap(lamps), Action.AllOff("Hall", listOf(lamps, lamp)), scene("Quiet", lamps.entityId)).forEach {
        assertEquals(Verdict.Send(it), decide(it, house, s, seen))
      }
    }
    val odd = group("all", lamp.entityId, "switch.x7")
    val other = haHouse(haArea("hall", odd, lamp))
    assertEquals("This also changes X7.", text(decide(Action.Tap(odd), other, asks)))
    assertEquals("That includes all.", text(decide(Action.AllOff("Hall", listOf(odd, lamp)), other, asks)))
    assertEquals("This also changes X7.", text(decide(scene("Quiet", odd.entityId), other, asks, seen)))
    assertTrue(decide(Action.Tap(odd), other, kids) is Verdict.Refuse)
  }

  @Test fun `a cover group with a door in it asks, one of blinds only stays one tap`() {
    val seen = setOf("scene.x")
    fun covers(id: String, vararg members: String) = haDetail("cover.$id", state = "closed", name = id).copy(members = members.toList())
    val direct = covers("all", "cover.blind", "cover.big_door")
    val outer = covers("outer", "cover.blind", "cover.all")
    val gate = haDetail("cover.g1", state = "closed", cls = "gate", name = "Drive")
    val house = haHouse(haArea("hall", direct, outer, covers("way", "cover.g1"), blind("closed")), haArea("garage", garage("closed"), gate))
    listOf(direct to "Big door", outer to "Big door", covers("way", "cover.g1") to "Drive").forEach { (g, door) ->
      val asked = (decide(Action.Tap(g), house, asks) as Verdict.Ask).question
      assertEquals("Open ${g.friendlyName}?", asked.title)
      assertEquals("This also opens or closes $door.", asked.text)
      assertEquals("This also opens or closes $door.", text(decide(scene("Quiet", g.entityId), house, asks, seen)))
      assertEquals("That includes ${g.friendlyName}.", text(decide(Action.AllOff("Hall", listOf(lamp, g)), house, asks)))
      assertEquals(HaDashboardGuard.KIDS, (decide(Action.Tap(g), house, kids) as Verdict.Refuse).text)
      assertEquals(HaDashboardGuard.KIDS, (decide(scene("Quiet", g.entityId), house, kids, seen) as Verdict.Refuse).text)
    }
    assertEquals(listOf(blind("closed")), HaDashboardGuard.visible(house, kids).areas.first().details)
    val blinds = covers("all", "cover.blind")
    val calm = haHouse(haArea("hall", blinds, blind("closed")))
    listOf(asks, kids).forEach { s ->
      listOf(Action.Tap(blinds), scene("Quiet", blinds.entityId)).forEach { assertEquals(Verdict.Send(it), decide(it, calm, s, seen)) }
    }
    val odd = covers("all", "cover.blind", "cover.x7")
    assertEquals("This also opens or closes X7.",
        text(decide(Action.Tap(odd), haHouse(haArea("hall", odd, blind("closed"))), asks)))
  }

  @Test fun `what the page leaves out but the group's list tells is judged by its name and class`() {
    val seen = setOf("scene.x")
    val shades = haDetail("cover.all", state = "closed", name = "all").copy(members = listOf("cover.x7"))
    val plugs = group("all", "switch.desk_power", "switch.inner")
    val inner = group("inner", "switch.panel_led")
    fun house(g: HaDashboardApi.Detail, vararg hidden: HaDashboardApi.Detail) = haHouse(haArea("hall", g)).copy(members = hidden.toList())
    listOf(house(shades, haDetail("cover.x7", state = "closed", cls = "shade", name = "Shade")) to shades,
        house(plugs, haDetail("switch.desk_power", name = "Desk"), inner, haDetail("switch.panel_led", name = "Panel")) to plugs).forEach { (h, g) ->
      listOf(Action.Tap(g), Action.AllOff("Hall", listOf(g)), scene("Quiet", g.entityId)).forEach {
        assertEquals(Verdict.Send(it), decide(it, h, asks, seen))
        assertEquals(Verdict.Send(it), decide(it, h, kids, seen))
      }
    }
    val door = house(shades, haDetail("cover.x7", state = "closed", cls = "door", name = "Porch"))
    assertEquals("This also opens or closes Porch.", text(decide(Action.Tap(shades), door, asks)))
    assertTrue(decide(Action.Tap(shades), door, kids) is Verdict.Refuse)
    assertEquals(emptyList<HaDashboardApi.Detail>(), HaDashboardGuard.visible(door, kids).areas.single().details)
    // Still nobody's: one that isn't there, deep down too, and a group of anything.
    assertTrue(decide(Action.Tap(plugs), house(plugs, haDetail("switch.desk_power", name = "Desk"), inner), asks) is Verdict.Ask)
    val any = shades.copy(members = listOf("group.more"))
    listOf(Action.Tap(any), Action.AllOff("Hall", listOf(any))).forEach {
      assertTrue(decide(it, house(any, haDetail("group.more", name = "More")), asks) is Verdict.Ask)
    }
  }

  @Test fun `a cover without a room that doesn't say what it is goes on asking, though it was read`() {
    val seen = setOf("scene.x")
    fun hall(vararg members: String) = haDetail("cover.all", state = "closed", name = "all").copy(members = members.toList())
    fun ways(g: HaDashboardApi.Detail) = listOf(Action.Tap(g), Action.AllOff("Hall", listOf(g)), scene("Quiet", g.entityId), scene("Quiet", "light.a", "cover.x7"))
    fun house(g: HaDashboardApi.Detail, vararg read: HaDashboardApi.Detail) = haHouse(haArea("hall", g)).copy(members = read.toList())
    for (cls in listOf(null, "")) for (name in listOf("Porch", "Garage door")) {
      val porch = haDetail("cover.x7", state = "closed", cls = cls, name = name)
      val inner = haDetail("cover.inner", state = "closed", name = "inner").copy(members = listOf(porch.entityId))
      listOf(hall(porch.entityId) to house(hall(porch.entityId), porch), hall(inner.entityId) to house(hall(inner.entityId), inner, porch)).forEach { (g, h) ->
        ways(g).forEach {
          assertTrue("$name $it", decide(it, h, asks, seen) is Verdict.Ask)
          assertTrue("$name $it", decide(it, h, kids, seen) is Verdict.Refuse)
        }
      }
    }
    // One that says it is a blind, by its class or its name, and a group of those are harmless.
    val shade = haDetail("cover.x7", state = "closed", cls = "shade", name = "Porch")
    listOf(shade, shade.copy(deviceClass = null, friendlyName = "Porch blind")).forEach { d ->
      val inner = haDetail("cover.inner", state = "closed", name = "inner").copy(members = listOf(d.entityId))
      val g = hall(inner.entityId)
      ways(g).forEach { a -> listOf(asks, kids).forEach { s -> assertEquals(Verdict.Send(a), decide(a, house(g, inner, d), s, seen)) } }
    }
  }

  @Test fun `covers that don't say what they are ask once in a scene or group, for exactly those covers`() {
    fun cover(id: String, name: String, cls: String? = null) = haDetail("cover.$id", state = "closed", cls = cls, name = name)
    val porch = cover("porch", "Porch")
    val side = cover("side", "Side")
    val all = cover("all", "All").copy(members = listOf(porch.entityId))
    val both = all.copy(members = listOf(porch.entityId, side.entityId))
    val ask = "Home Assistant doesn't say whether Porch is a blind or a door."
    fun yes(v: Verdict) = when (val a = (v as Verdict.Ask).question.action) { is Action.Tap -> a.yes; is Action.Scene -> a.yes; else -> null }
    // In a room and in none.
    for (house in listOf(haHouse(haArea("hall", all, porch, side)), haHouse(haArea("hall", all)).copy(members = listOf(porch, side)))) {
      for (a in listOf(Action.Tap(all), scene("Quiet", "light.a", porch.entityId), scene("Quiet", all.entityId))) {
        val v = decide(a, house, asks)
        assertEquals("$ask It asks only once.", text(v))
        val key = requireNotNull(yes(v))
        assertTrue("$a", decide(a, house, asks, setOf(key)) is Verdict.Send)
        assertTrue("another one's yes", decide(a, house, asks, setOf("scene.x", all.entityId, "$key,cover.more")) is Verdict.Ask)
        assertEquals("kids", HaDashboardGuard.KIDS, (decide(a, house, kids, setOf(key)) as Verdict.Refuse).text)
        // It turned out to be a door.
        val door = porch.copy(deviceClass = "door")
        val now = haHouse(haArea("hall", all, door))
        assertEquals("This also opens or closes Porch.", text(decide(a, now, asks, setOf(key))))
        assertEquals("no yes to a door", null, yes(decide(a, now, asks, setOf(key))))
      }
    }
    val house = haHouse(haArea("hall", both, porch, side, garage("closed")))
    val key = CcUnclear.yes(CcEntity(all.entityId, "", mapOf("entity_id" to all.members)), mapOf(porch.entityId to CcEntity(porch.entityId, "")))
    assertEquals("Home Assistant doesn't say whether Porch and Side are blinds or doors. It asks only once.",
        text(decide(Action.Tap(both), house, asks, setOf(requireNotNull(key)))))
    // Next to a known door, or a script or button, no yes is kept.
    decide(scene("Quiet", porch.entityId, "cover.big_door"), house, asks).let {
      assertEquals("This also opens or closes Big door and Porch.", text(it))
      assertEquals(null, yes(it))
    }
    for (more in listOf("script.x", "button.x")) decide(scene("Quiet", porch.entityId, more), house, asks).let {
      assertEquals(more, ask, text(it))
      assertEquals(more, null, yes(it))
    }
    sends(porch, decide(Action.Tap(porch), house, asks))
    sends(porch, decide(Action.Tap(porch), house, kids))
  }

  @Test fun `a member of a kind nobody can judge keeps its group asking, though it was read`() {
    val seen = setOf("scene.x")
    listOf("script.x7", "button.x7", "input_button.x7", "group.x7", "automation.x7", "vacuum.x7", "lock.x7", "valve.x7",
        "alarm_control_panel.x7").forEach { id ->
      val hidden = haDetail(id, name = "Quiet thing")
      listOf(group("all", "light.a", id), haDetail("cover.all", state = "closed", name = "all").copy(members = listOf(id))).forEach { g ->
        // Directly, and in a group in the group.
        val outer = g.copy(members = listOf("switch.inner"))
        listOf(g to haHouse(haArea("hall", g)).copy(members = listOf(hidden)),
            outer to haHouse(haArea("hall", outer)).copy(members = listOf(group("inner", id), hidden))).forEach { (tile, house) ->
          listOf(Action.Tap(tile), scene("Quiet", tile.entityId), Action.AllOff("Hall", listOf(tile))).forEach {
            assertTrue("$id $it", decide(it, house, asks, seen) is Verdict.Ask)
            assertTrue("$id $it", decide(it, house, kids, seen) is Verdict.Refuse)
          }
        }
      }
    }
  }

  @Test fun `a lamp nobody read never makes a group ask, a switch, helper, button, cover or lock does`() {
    val seen = setOf("scene.x")
    listOf(haDetail("light.all", name = "all"), haDetail("switch.all", name = "all")).forEach { d ->
      val g = d.copy(members = listOf("light.x7"))
      listOf(Action.Tap(g), Action.AllOff("Hall", listOf(g)), scene("Quiet", g.entityId)).forEach {
        assertEquals(Verdict.Send(it), decide(it, haHouse(haArea("hall", g)), asks, seen))
      }
    }
    listOf("switch.x7", "input_boolean.x7", "button.x7", "cover.x7", "lock.x7").forEach { id ->
      val g = group("all", "light.x7", id)
      listOf(Action.Tap(g), Action.AllOff("Hall", listOf(g)), scene("Quiet", g.entityId)).forEach {
        assertTrue("$id $it", decide(it, haHouse(haArea("hall", g)), asks, seen) is Verdict.Ask)
      }
    }
  }

  private fun scene(name: String, vararg members: String) = Action.Scene("scene.x", name, members.toList())

  @Test fun `a scene that touches a lock or a door asks every time, others run`() {
    val movie = scene("Movie", "light.a")
    assertEquals(Verdict.Send(movie), decide(movie, haHouse(), asks))
    val seen = setOf("scene.x")
    assertEquals("Run I'm home?", title(decide(scene("I'm home", "light.a", "lock.front"), haHouse(), asks, seen)))
    assertEquals("Run Unlock all?", title(decide(scene("Unlock all", "light.a"), haHouse(), asks, seen)))
    val house = haHouse(haArea("hall", garage("closed")))
    assertEquals("Run Arrive?", title(decide(scene("Arrive", "cover.big_door"), house, asks, seen)))
  }

  private fun text(v: Verdict) = (v as Verdict.Ask).question.text

  @Test fun `a scene asks for what its members' own tiles ask for, and says what`() {
    val seen = setOf("scene.x")
    val water = haDetail("switch.water_main", name = "Main")
    val door = haDetail("cover.porch", cls = "door", name = "Porch")
    val house = haHouse(haArea("hall", lock("locked"), garage("closed"), water, door))
    fun about(vararg members: String) = text(decide(scene("Quiet", *members), house, asks, seen))
    assertEquals("This also controls the water.", about("light.a", "switch.water_main"))
    assertEquals("This also locks or unlocks Front door.", about("lock.front"))
    assertEquals("This also controls the water and opens or closes Big door.", about("cover.big_door", "switch.water_main"))
    assertEquals("This also opens or closes Porch.", about("cover.porch"))
    assertEquals("Open Porch?", title(tap(door.copy(state = "closed"))))
    sends(door, tap(door, asks.copy(askGarage = false)))
    assertTrue(tap(door, kids) is Verdict.Refuse)
    assertEquals("This also changes the alarm.", about("alarm_control_panel.home"))
    // In no room: known by its id alone.
    assertEquals("This also controls the water.", text(decide(scene("Quiet", "switch.water_main"), haHouse(), asks, seen)))
    assertEquals("This also locks or unlocks Front and controls the water and changes the alarm. 1 more couldn't be checked.",
        text(decide(scene("Quiet", "lock.front", "cover.big_door", "switch.water_main", "alarm_control_panel.home"),
            haHouse(), asks, seen)))
  }

  @Test fun `a scene's question says each verb once and keeps different ones apart`() {
    fun door(id: String) = haDetail("cover.$id", cls = "door", name = id.uppercase())
    val house = haHouse(haArea("hall", door("a"), door("b"), door("c"), door("d"), lock("locked")))
    fun about(vararg members: String) = text(decide(scene("Quiet", *members), house, asks))
    assertEquals("This also opens or closes A and B.", about("cover.a", "cover.b"))
    assertEquals("This also opens or closes A, B and C.", about("cover.a", "cover.b", "cover.c"))
    assertEquals("This also opens or closes A, B, C and 1 more.", about("cover.a", "cover.b", "cover.c", "cover.d"))
    assertEquals("This also locks or unlocks Front door and opens or closes A and B.", about("cover.a", "lock.front", "cover.b"))
    assertEquals("This also locks or unlocks Front door, opens or closes A, B and 2 more.",
        about("lock.front", "cover.a", "cover.b", "cover.c", "cover.d"))
    assertEquals("a lock or the alarm is never one of the others", "This also locks or unlocks Front door, changes the alarm, opens or closes A and 3 more.",
        about("alarm_control_panel.home", "cover.a", "cover.b", "cover.c", "cover.d", "lock.front"))
    assertEquals("This also locks or unlocks Front door, controls the water, changes the alarm, opens or closes A and 1 more.",
        about("cover.a", "cover.b", "alarm_control_panel.home", "switch.water_main", "lock.front"))
    assertEquals("This also locks or unlocks Front door, B, C, D, opens or closes A and 1 more.",
        about("cover.a", "cover.b", "lock.front", "lock.b", "lock.c", "lock.d"))
  }

  @Test fun `a scene with a cover outside every room asks, a known blind does not`() {
    val seen = setOf("scene.x")
    val shade = scene("Quiet", "cover.blind")
    assertEquals("This also opens or closes Blind.", text(decide(shade, haHouse(), asks, seen)))
    assertEquals(Verdict.Send(shade), decide(shade, haHouse(haArea("hall", blind("open"))), asks, seen))
    val garageBlind = scene("Quiet", "cover.garage_blind")
    val garage = haHouse(haArea("garage", haDetail("cover.garage_blind", state = "open", cls = "blind")))
    assertTrue("an id that starts with garage asks", decide(garageBlind, garage, asks, seen) is Verdict.Ask)
  }

  @Test fun `a scene with the car's lock asks with the unlock question off`() {
    val relaxed = asks.copy(askUnlock = false, askGarage = false, askValve = false, askScenes = false)
    val car = CcTeslaIds(name = "Bolt", car = mapOf(CcCarRole.LOCK to "lock.bolt", CcCarRole.TRUNK to "cover.bolt_rear",
        CcCarRole.CHARGE_SWITCH to "switch.bolt"))
    val rear = haHouse(haArea("drive", haDetail("cover.bolt_rear", state = "closed", cls = "shade", name = "Rear")))
    assertEquals("This also locks or unlocks Bolt.", text(decide(scene("Quiet", "lock.bolt"), haHouse(), relaxed, car = car)))
    assertEquals("This also opens or closes Rear.", text(decide(scene("Quiet", "cover.bolt_rear"), rear, relaxed, car = car)))
    assertTrue(decide(scene("Quiet", "switch.bolt"), haHouse(), kids, car = car) is Verdict.Refuse)
  }

  @Test fun `kids mode knows the car's switches by name before Control Center does`() {
    fun switch(id: String, name: String = id) = haDetail("switch.$id", state = "on", name = name)
    listOf(switch("tesla_sentry_mode"), switch("tesla_charge"), switch("model_y_charger"), switch("plug", "Car charging")).forEach {
      assertTrue(it.entityId, tap(it, kids) is Verdict.Refuse)
      sends(it, tap(it))
    }
    listOf(switch("phone_charger"), switch("lamp"), switch("car_port_light"), switch("discharge", "Car discharge"),
        switch("cargo_charger")).forEach { sends(it, tap(it, kids)) }
  }

  @Test fun `kids mode refuses a scene with a member it hides or holds`() {
    val heat = haDetail("climate.c", state = "heat", target = 20f)
    val house = haHouse(haArea("hall", lock("locked"), garage("closed"), heat))
    listOf("lock.front", "cover.big_door", "switch.water_main", "camera.door", "alarm_control_panel.home").forEach {
      assertTrue(it, decide(scene("Quiet", "light.a", it), house, kids) is Verdict.Refuse)
    }
    val warm = scene("Quiet", "climate.c")
    assertEquals(Verdict.Send(warm), decide(warm, house, kids))
    assertTrue(decide(warm, house, kids.copy(kidsLockThermostat = true)) is Verdict.Refuse)
  }

  @Test fun `lamps, known blinds, heating and music in a scene stay one tap`() {
    val calm = scene("Quiet", "light.a", "cover.blind", "climate.c", "media_player.m", "switch.lamp")
    assertEquals(Verdict.Send(calm), decide(calm, haHouse(haArea("hall", blind("open"))), asks))
  }

  @Test fun `a scene nobody knows the members of asks once, the last read decides`() {
    val unknown = Action.Scene("scene.x", "Movie")
    val seen = setOf("scene.x")
    val asked = decide(unknown, haHouse(), asks)
    assertEquals("Run Movie?", title(asked))
    assertEquals("This page can't see what it controls. It asks only once.", text(asked))
    assertEquals(Verdict.Send(unknown), decide(unknown, haHouse(), asks, approved = seen))
    assertEquals("Run Movie?", title(decide(unknown, haHouse(), asks, seen))) // run before anybody was asked: no yes
    assertEquals(Verdict.Send(unknown), decide(unknown, haHouse(), asks, setOf(CcPolicy.unlisted("scene.x")))) // a yes in Control Center
    assertEquals("Run Movie?", title(decide(unknown, haHouse(), asks.copy(askScenes = false))))
    val named = Action.Scene("scene.x", "Unlock all")
    assertEquals("Run Unlock all?", title(decide(named, haHouse(), asks, seen, approved = seen)))
    assertTrue(decide(unknown, haHouse(), kids) is Verdict.Refuse)
    assertTrue(decide(unknown, haHouse(), kids, seen) is Verdict.Refuse)
    assertEquals(Verdict.Send(unknown), decide(unknown, haHouse(), kids, approved = seen))
    assertTrue(decide(named, haHouse(), kids, seen, approved = seen) is Verdict.Refuse)
    assertTrue(HaDashboardGuard.approves(unknown))
    assertTrue(HaDashboardGuard.approves(scene("Movie"))) // an empty list says no more
    assertEquals("Run Movie?", title(decide(scene("Movie"), haHouse(), asks)))
    assertFalse(HaDashboardGuard.approves(named))
    assertFalse(HaDashboardGuard.approves(scene("Movie", "light.a")))
    val changed = haHouse(scenes = listOf(HaDashboardApi.Scene("scene.x", "Movie", listOf("lock.front"))))
    assertEquals("Run Movie?", title(decide(scene("Movie", "light.a"), changed, asks)))
  }

  @Test fun `a scene for many things asks until it was confirmed once`() {
    val all = scene("Evening", "light.a", "light.b", "light.c", "light.d", "light.e", "light.f")
    assertEquals("Run Evening?", title(decide(all, haHouse(), asks)))
    assertEquals(Verdict.Send(all), decide(all, haHouse(), asks, setOf("scene.x")))
    assertEquals(Verdict.Send(all), decide(all, haHouse(), asks.copy(askScenes = false)))
  }

  @Test fun `in kids mode a scene that would ask does not run`() {
    listOf(scene("I'm home", "lock.front"), Action.Scene("scene.x", "Movie"),
        scene("Evening", "light.a", "light.b", "light.c", "light.d", "light.e", "light.f")).forEach {
      assertTrue(it.name, decide(it, haHouse(), kids) is Verdict.Refuse)
    }
    val movie = scene("Movie", "light.a")
    assertEquals(Verdict.Send(movie), decide(movie, haHouse(), kids))
  }

  @Test fun `the page and Control Center judge a scene by one rule`() {
    val read = listOf(haDetail("switch.desk", name = "Desk"), haDetail("switch.relay", name = "Garage door"),
        haDetail("input_boolean.guests", name = "Guests"), haDetail("input_boolean.a", name = "Front door lock"),
        haDetail("cover.shade", state = "open", cls = "shade", name = "Shade"), haDetail("cover.porch", state = "open", cls = "door", name = "Porch"))
    val house = haHouse().copy(members = read)
    val entities = read.associate { it.entityId to HaDashboardGuard.entity(it) }
    val members = read.map { it.entityId } + listOf("light.gone", "switch.gone", "input_boolean.gone", "cover.gone", "lock.gone", "group.gone")
    val names = listOf("Open front door", "Front doors", "Unlock all", "Water main", "Garage door opener", "Doorbell", "Outdoor lights", "Movie")
    (members.map { scene("Quiet", "light.a", it) } + names.map { Action.Scene("scene.x", it) }).forEach { a ->
      val e = CcEntity(a.id, "", mapOf("friendly_name" to a.name, "entity_id" to a.members.orEmpty()))
      val seen = setOf(e.id, CcPolicy.unlisted(e.id))
      listOf(asks, kids, kids.copy(kidsHideLocks = false, kidsHideGarage = false, kidsHideValve = false, kidsHideSecurity = false)).forEach { s ->
        val sends = CcPolicy.refusal(e, CcCalls.run(e), s, confirmed = false, entities = entities) { seen } == null
        assertEquals("$a kids=${s.kids}", sends, decide(a, house, s, seen) is Verdict.Send)
      }
    }
    val quiet = scene("Quiet", "light.a", "switch.gone")
    assertEquals("Home Assistant can't reach everything in Quiet right now", (decide(quiet, house, kids) as Verdict.Refuse).text)
    assertEquals(Verdict.Send(quiet), decide(quiet, house, asks))
  }

  @Test fun `whatever was asked, and every door, is never repeated by the platform`() {
    assertTrue(HaDashboardGuard.once(scene("I'm home", "lock.front"), asked = true))
    assertTrue(HaDashboardGuard.once(Action.Tap(garage("closed")), asked = false))
    assertFalse(HaDashboardGuard.once(Action.Tap(haDetail("light.a")), asked = false))
  }

  @Test fun `lamps, dimmers and thermostats go at once`() {
    val lamp = haDetail("light.lamp", bri = 40)
    val heat = haDetail("climate.c", state = "heat", target = 20f)
    val house = haHouse(haArea("hall", lamp, heat))
    listOf(Action.Tap(lamp), Action.Dim(lamp, 10), Action.Temp(heat, 21f)).forEach {
      assertEquals(Verdict.Send(it), decide(it, house, asks))
    }
    val held = kids.copy(kidsLockThermostat = true)
    assertTrue(decide(Action.Temp(heat, 21f), house, held) is Verdict.Refuse)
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

  private inner class Page(var settings: ControlCenterConfig.Settings = asks, val action: Action = Action.Tap(lock("locked")),
      var house: HaDashboardApi.House? = haHouse(haArea("hall", lock("locked")))) {
    var now = 10_000L
    val sent = mutableListOf<Action>()
    val refused = mutableListOf<String>()
    val asked = mutableListOf<Boolean>()
    val gate = HaDashboardGate({ decide(it, house, settings) }, { now }, { a, wasAsked -> sent += a; asked += wasAsked },
        { refused += it })
    fun ask(): HaDashboardGuard.Question {
      gate.request(action)
      return look()
    }
    /** The open question, drawn and looked at. */
    fun look(): HaDashboardGuard.Question {
      val q = requireNotNull(gate.question)
      gate.shown(q)
      now += HaDashboardGate.DOUBLE_TAP_MS
      return q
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
    assertEquals(listOf(true), p.asked)
    assertNull(p.gate.question)
  }

  @Test fun `a double tap does not answer it, counted from when the card is seen`() {
    val p = Page()
    p.gate.request(p.action)
    val q = requireNotNull(p.gate.question)
    p.now += 5_000 // a slow first drawing
    p.gate.confirm(q)
    assertEquals(q, p.gate.question)
    p.gate.shown(q)
    p.now += HaDashboardGate.DOUBLE_TAP_MS - 1
    p.gate.shown(q) // drawn again: the time does not start over
    p.gate.confirm(q)
    p.gate.cancel()
    assertNotNull(p.gate.question)
    assertEquals(emptyList<Action>(), p.sent)
    p.now += 1
    p.gate.confirm(q)
    assertEquals(1, p.sent.size)
  }

  @Test fun `kids mode switched on during All off leaves the hidden water main alone`() {
    val lamp = haDetail("light.lamp")
    val valve = haDetail("switch.water_main", name = "Water")
    val p = Page(action = Action.AllOff("Cellar", listOf(lamp, valve)), house = haHouse(haArea("cellar", lamp, valve)))
    val q = p.ask()
    p.settings = kids
    p.gate.confirm(q)
    assertEquals(listOf<Action>(Action.AllOff("Cellar", listOf(lamp))), p.sent)
  }

  @Test fun `Try again after All off asks only when what failed asks`() {
    val lamp = haDetail("light.lamp")
    val valve = haDetail("switch.water_main", name = "Water")
    val house = haHouse(haArea("cellar", lamp, valve))
    fun left(d: HaDashboardApi.Detail) = Action.AllOff("Cellar", listOf(d), before = 1)
    assertEquals(Verdict.Send(left(lamp)), decide(left(lamp), house, asks))
    assertEquals(left(valve), (decide(left(valve), house, asks) as Verdict.Ask).question.action)
    // Kids mode came on meanwhile and hides it: nothing is sent, so nothing is claimed.
    assertTrue(decide(left(valve), house, kids) is Verdict.Refuse)
  }

  @Test fun `a question that became another one is asked anew, not sent`() {
    fun house(vararg members: String) = haHouse(scenes = listOf(HaDashboardApi.Scene("scene.x", "Home", members.toList())))
    val p = Page(action = scene("Home", "lock.front"), house = house("lock.front"))
    val first = p.ask()
    p.house = house("lock.front", "lock.back")
    p.gate.confirm(first)
    assertEquals(emptyList<Action>(), p.sent)
    val second = p.look()
    assertNotEquals(first, second)
    p.gate.confirm(second)
    assertEquals(listOf<Action>(scene("Home", "lock.front", "lock.back")), p.sent)
    // The same through a fresh read.
    p.gate.request(p.action)
    val third = p.look()
    p.house = house("lock.back")
    p.gate.recheck()
    assertNotEquals(third, p.gate.question)
    p.gate.confirm(third)
    assertEquals(1, p.sent.size)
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
    assertEquals(listOf(false), p.asked)
    assertNull(p.gate.question)
  }
}
