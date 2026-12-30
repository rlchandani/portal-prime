/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Home Assistant card claims, against a made-up server. No network. */
class HaTileTruthTest {
  private val lamp = "light.example"

  private fun state(id: String, raw: String, unit: String = "") = HaClient.parseState(JSONObject()
      .put("entity_id", id).put("state", raw)
      .put("attributes", JSONObject().put("unit_of_measurement", unit)))

  /** [onSend] decides what a request does; [house] is what a read finds. */
  private class FakeHouse(val house: MutableMap<String, HaClient.EntityState> = mutableMapOf()) : HaTileLink {
    val sent = mutableListOf<String>()
    var onSend: suspend (String) -> HaReply = { HaReply.DONE }
    var beforeAnswer: suspend (List<HaClient.EntityState>) -> Unit = {}

    override suspend fun read(ids: List<String>): List<HaClient.EntityState> {
      val answers = ids.mapNotNull { house[it] }
      beforeAnswer(answers)
      return answers
    }
    override suspend fun runScene(id: String) = send("run $id", id)
    override suspend fun turn(id: String, on: Boolean) = send(if (on) "on $id" else "off $id", id)
    override suspend fun toggle(id: String) = send("toggle $id", id)
    private suspend fun send(what: String, id: String): HaReply { sent += what; return onSend(id) }
  }

  private fun FakeHouse.put(state: HaClient.EntityState) { house[state.entityId] = state }

  private fun HaTileRunner.status(id: String) = truth.view(id).status

  @Test
  fun `a lamp that did not switch goes back, says so, then stops saying it`() = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "off")); onSend = { HaReply.REFUSED } }
    val note = CompletableDeferred<Unit>()
    val tiles = HaTileRunner(0, house, pause = { note.await() })
    tiles.readAll(listOf(lamp))
    val tap = launch { tiles.tap(lamp) }
    repeat(5) { yield() }
    assertEquals("Didn't switch", tiles.status(lamp))
    assertFalse(tiles.truth.view(lamp).on)
    note.complete(Unit)
    tap.join()
    assertEquals("Off", tiles.status(lamp))
  }

  @Test
  fun `a scene that failed says so`() = runBlocking {
    val scene = "scene.example"
    val house = FakeHouse().apply { onSend = { HaReply.REFUSED } }
    var during = ""
    lateinit var tiles: HaTileRunner
    tiles = HaTileRunner(0, house, pause = { during = tiles.status(scene) })
    tiles.tap(scene)
    assertEquals("Didn't run", during)
    assertEquals("Scene", tiles.status(scene))
    assertEquals(listOf("run $scene"), house.sent)
  }

  @Test
  fun `a lost reply is no failure while the lamp may still come on`() {
    val off = HaTileTruth().startRead().let { it.read(lamp, it.clock, state(lamp, "off")) }
    val tapped = off.tap(lamp)
    val lost = tapped.answered(lamp, tapped.sending(lamp)!!, HaReply.LOST).startRead()
    assertFalse(lost.view(lamp).failed)
    assertEquals("On", lost.read(lamp, lost.clock, state(lamp, "on")).view(lamp).status)
    val never = lost.read(lamp, lost.clock, state(lamp, "off"), lastLook = true)
    assertEquals("Didn't switch", never.view(lamp).status)
  }

  @Test
  fun `heat and idle count as switched on`() {
    for ((id, raw) in listOf("climate.example" to "heat", "media_player.example" to "idle")) {
      val off = HaTileTruth().startRead().let { it.read(id, it.clock, state(id, "off")) }
      val tapped = off.tap(id)
      val sent = tapped.answered(id, tapped.sending(id)!!, HaReply.DONE).startRead()
      val seen = sent.read(id, sent.clock, state(id, raw), lastLook = true)
      assertFalse(seen.view(id).failed)
      assertEquals(raw.replaceFirstChar { it.uppercase() }, seen.view(id).status)
    }
  }

  @Test
  fun `a slow read that began before the tap does not take the tap back`() = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "off")) }
    val tiles = HaTileRunner(0, house, pause = {})
    tiles.readAll(listOf(lamp))
    val slow = CompletableDeferred<Unit>()
    house.beforeAnswer = { slow.await() }
    val read = async { tiles.readAll(listOf(lamp)) }
    yield()
    house.beforeAnswer = {}
    house.onSend = { house.put(state(lamp, "on")); HaReply.DONE }
    tiles.tap(lamp)
    assertEquals("On", tiles.status(lamp))
    slow.complete(Unit)
    read.await()
    assertEquals("On", tiles.status(lamp))
  }

  @Test
  fun `a lamp that reports late stays on, one that never does says so`() = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "off")) }
    val seen = mutableListOf<String>()
    lateinit var tiles: HaTileRunner
    tiles = HaTileRunner(0, house, pause = { seen += tiles.status(lamp); if (seen.size == 2) house.put(state(lamp, "on")) })
    tiles.readAll(listOf(lamp))
    tiles.tap(lamp)
    assertEquals(listOf("On", "On"), seen)
    assertEquals("On", tiles.status(lamp))
    // Now it accepts the tap and stays on.
    seen.clear()
    house.put(state(lamp, "on"))
    tiles.tap(lamp)
    assertEquals(List(4) { "Off" } + "Didn't switch", seen)
    assertEquals("On", tiles.status(lamp))
  }

  @Test
  fun `a round that overtakes the last look does not leave the tile on for good`() {
    val off = HaTileTruth().startRead().let { it.read(lamp, it.clock, state(lamp, "off")) }
    val tapped = off.tap(lamp)
    val look = tapped.answered(lamp, tapped.sending(lamp)!!, HaReply.DONE).startRead()
    val round = look.startRead()
    val after = round.readAll(round.clock, listOf(lamp), listOf(state(lamp, "off")))
        .read(lamp, look.clock, state(lamp, "off"), lastLook = true)
    assertEquals("Didn't switch", after.view(lamp).status)
    assertFalse(after.view(lamp).on)
  }

  @Test
  fun `a script that has already ended is no failure`() = runBlocking {
    val script = "script.example"
    val house = FakeHouse().apply { put(state(script, "off")) }
    val seen = mutableListOf<String>()
    lateinit var tiles: HaTileRunner
    tiles = HaTileRunner(0, house, pause = { seen += tiles.status(script) })
    tiles.readAll(listOf(script))
    tiles.tap(script)
    assertFalse("Didn't switch" in seen)
    assertEquals("Off", tiles.status(script))
  }

  @Test
  fun `a sensor that was never read is still a sensor`() {
    assertTrue(HaTileTruth.isReadOnly("sensor.example"))
    assertTrue(HaTileTruth.isReadOnly("binary_sensor.example"))
    assertFalse(HaTileTruth.isReadOnly(lamp))
    assertEquals("—", HaTileTruth().value("sensor.example"))
  }

  @Test
  fun `one missed read keeps the value, two dim it, an answer brings it back`() = runBlocking {
    val sensor = "sensor.example"
    val house = FakeHouse().apply { put(state(sensor, "21.5", "°C")) }
    val tiles = HaTileRunner(0, house)
    tiles.readAll(listOf(sensor))
    house.house.clear()
    tiles.readAll(listOf(sensor))
    assertEquals("21.5°C", tiles.truth.value(sensor))
    assertFalse(tiles.truth.view(sensor).dim)
    tiles.readAll(listOf(sensor))
    assertEquals("21.5°C", tiles.truth.value(sensor))
    assertTrue(tiles.truth.view(sensor).dim)
    house.put(state(sensor, "22", "°C"))
    tiles.readAll(listOf(sensor))
    assertEquals("22°C", tiles.truth.value(sensor))
    assertFalse(tiles.truth.view(sensor).dim)
  }

  @Test
  fun `a lamp without power is not called off`() = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "unavailable")) }
    val tiles = HaTileRunner(0, house)
    tiles.readAll(listOf(lamp))
    assertEquals("—", tiles.status(lamp))
  }

  /** Two taps while the first is on its way; [ok] is the first answer. */
  private fun twoQuickTaps(ok: Boolean): Pair<FakeHouse, HaTileRunner> = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "off")) }
    val tiles = HaTileRunner(0, house, pause = {})
    tiles.readAll(listOf(lamp))
    val first = CompletableDeferred<Unit>()
    house.onSend = {
      first.await()
      if (ok) house.put(state(lamp, if (house.house.getValue(lamp).on) "off" else "on"))
      if (ok) HaReply.DONE else HaReply.REFUSED
    }
    val one = launch { tiles.tap(lamp) }
    yield()
    assertEquals("On", tiles.status(lamp))
    val two = launch { tiles.tap(lamp) }
    yield()
    assertEquals("Off", tiles.status(lamp))
    assertEquals(1, house.sent.size)
    first.complete(Unit)
    one.join()
    two.join()
    house to tiles
  }

  @Test
  fun `two quick taps end where they began`() {
    val (house, tiles) = twoQuickTaps(ok = true)
    assertEquals(listOf("on $lamp", "off $lamp"), house.sent)
    assertEquals("Off", tiles.status(lamp))
  }

  @Test
  fun `a second tap after a failed first one sends nothing more`() {
    val (house, tiles) = twoQuickTaps(ok = false)
    assertEquals(1, house.sent.size)
    assertEquals("Off", tiles.status(lamp))
  }

  @Test
  fun `a second tap after a lost reply is sent once the lamp can be read`() = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "off")) }
    val tiles = HaTileRunner(0, house, pause = {})
    tiles.readAll(listOf(lamp))
    val lost = CompletableDeferred<Unit>()
    house.onSend = {
      if (house.sent.size == 1) {
        lost.await()
        house.put(state(lamp, "on"))
        HaReply.LOST
      } else {
        house.put(state(lamp, "off"))
        HaReply.DONE
      }
    }
    val one = launch { tiles.tap(lamp) }
    yield()
    tiles.tap(lamp)
    lost.complete(Unit)
    one.join()
    assertEquals(listOf("on $lamp", "off $lamp"), house.sent)
    assertEquals("Off", tiles.status(lamp))
  }

  @Test
  fun `a second tap that could not be sent says so`() = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "off")) }
    val said = mutableListOf<String>()
    lateinit var tiles: HaTileRunner
    tiles = HaTileRunner(0, house, pause = { said += tiles.status(lamp) })
    tiles.readAll(listOf(lamp))
    val lost = CompletableDeferred<Unit>()
    house.onSend = { lost.await(); house.house.clear(); HaReply.LOST }
    val one = launch { tiles.tap(lamp) }
    yield()
    tiles.tap(lamp)
    lost.complete(Unit)
    one.join()
    assertEquals(1, house.sent.size)
    assertEquals("No answer", said.last())
  }

  @Test
  fun `a lock is not touched and the tile says so`() = runBlocking {
    val lock = "lock.example"
    val house = FakeHouse().apply { put(state(lock, "locked")) }
    var during = ""
    lateinit var tiles: HaTileRunner
    tiles = HaTileRunner(0, house, pause = { during = tiles.status(lock) })
    tiles.readAll(listOf(lock))
    tiles.tap(lock)
    assertEquals("Not from here", during)
    assertEquals("Locked", tiles.status(lock))
    assertEquals(emptyList<String>(), house.sent)
  }

  @Test
  fun `a cover gets one request per tap, even when it fails or is tapped again`() = runBlocking {
    val id = "cover.example"
    val house = FakeHouse().apply { put(state(id, "closed")) }
    val tiles = HaTileRunner(0, house, pause = {})
    tiles.readAll(listOf(id))
    assertEquals("Closed", tiles.status(id))
    val answer = CompletableDeferred<HaReply>()
    house.onSend = { answer.await() }
    val one = launch { tiles.tap(id) }
    yield()
    assertEquals("Closed", tiles.status(id)) // nothing is promised before it is seen
    val two = launch { tiles.tap(id) }
    yield()
    answer.complete(HaReply.REFUSED)
    one.join()
    two.join()
    assertEquals(listOf("toggle $id"), house.sent)
  }

  @Test
  fun `another connection forgets the old home and its late answers`() = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "on")) }
    val tiles = HaTileRunner(1, house, pause = {})
    tiles.readAll(listOf(lamp))
    val slow = CompletableDeferred<Unit>()
    house.beforeAnswer = { slow.await() }
    val read = launch { tiles.readAll(listOf(lamp)) }
    val answer = CompletableDeferred<HaReply>()
    house.onSend = { answer.await() }
    val tap = launch { tiles.tap(lamp) }
    yield()
    tiles.connectionIs(2)
    assertEquals("—", tiles.status(lamp))
    answer.complete(HaReply.DONE)
    slow.complete(Unit)
    read.join()
    tap.join()
    assertEquals("—", tiles.status(lamp))
    assertEquals(1, house.sent.size)
  }
}
