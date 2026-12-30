/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    override suspend fun move(id: String, open: Boolean) = send(if (open) "open $id" else "close $id", id)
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
    val tapped = off.tap(lamp, 0)
    val lost = tapped.answered(lamp, tapped.sending(lamp)!!, HaReply.LOST, 0).startRead()
    assertFalse(lost.view(lamp).failed)
    assertEquals("On", lost.read(lamp, lost.clock, state(lamp, "on")).view(lamp).status)
    val never = lost.read(lamp, lost.clock, state(lamp, "off"), lastLook = true)
    assertEquals("Didn't switch", never.view(lamp).status)
  }

  @Test
  fun `heat and idle count as switched on`() {
    for ((id, raw) in listOf("climate.example" to "heat", "media_player.example" to "idle")) {
      val off = HaTileTruth().startRead().let { it.read(id, it.clock, state(id, "off")) }
      val tapped = off.tap(id, 0)
      val sent = tapped.answered(id, tapped.sending(id)!!, HaReply.DONE, 0).startRead()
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
    val tapped = off.tap(lamp, 0)
    val look = tapped.answered(lamp, tapped.sending(lamp)!!, HaReply.DONE, 0).startRead()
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

  /** On, then off while the first is on its way. */
  private fun tappedTwice(second: Long = 1_000): HaTileTruth {
    val off = HaTileTruth().startRead().let { it.read(lamp, it.clock, state(lamp, "off")) }
    return off.tap(lamp, 0).tap(lamp, second)
  }

  @Test
  fun `a waiting second tap expires ten seconds after it was made`() {
    val twice = tappedTwice()
    val id = twice.sending(lamp)!!
    assertEquals("Off", twice.view(lamp).status)
    // Still in time: sent as soon as the lamp can be read.
    val lost = twice.answered(lamp, id, HaReply.LOST, 9_000).startRead()
    val seen = lost.read(lamp, lost.clock, state(lamp, "on"))
    assertEquals(false, seen.tick(lamp, 10_999).let { it.sendOwed(lamp, id, 10_999).asked(lamp) })
    // Too late, whether the reply was lost, came late or is still out.
    val late = seen.tick(lamp, 11_000)
    assertEquals("No answer", late.view(lamp).status)
    assertEquals(null, late.sendOwed(lamp, id, 11_000).sending(lamp))
    for (reply in HaReply.values()) {
      val after = twice.tick(lamp, 11_000).also { assertEquals("No answer", it.view(lamp).status) }
          .answered(lamp, id, reply, 11_500)
      assertEquals("No answer", after.view(lamp).status)
      assertEquals(null, after.nextAfter(lamp, id))
      assertEquals(null, after.sending(lamp))
      assertTrue(after.failed(lamp, id))
    }
  }

  @Test
  fun `a waiting second tap is dropped when the page is hidden, the first one is not`() = runBlocking {
    for (reply in listOf(HaReply.DONE, HaReply.LOST)) {
      val house = FakeHouse().apply { put(state(lamp, "off")) }
      val tiles = HaTileRunner(0, house, pause = {})
      tiles.readAll(listOf(lamp))
      val first = CompletableDeferred<Unit>()
      house.onSend = { first.await(); house.put(state(lamp, "on")); reply }
      val one = launch { tiles.tap(lamp) }
      yield()
      tiles.tap(lamp)
      tiles.hidden()
      first.complete(Unit)
      one.join()
      assertEquals(listOf("on $lamp"), house.sent)
      assertEquals("On", tiles.status(lamp))
    }
    // A single tap goes on as before.
    val single = HaTileTruth().tap(lamp, 0)
    assertEquals(single, single.hidden())
  }

  @Test
  fun `after three seconds without an answer the tile claims nothing`() {
    val off = HaTileTruth().startRead().let { it.read(lamp, it.clock, state(lamp, "off")) }
    val tapped = off.tap(lamp, 0)
    val id = tapped.sending(lamp)!!
    assertEquals("On", tapped.tick(lamp, 2_999).view(lamp).status)
    val slow = tapped.tick(lamp, 3_000)
    assertEquals(HaTileTruth.View("Sending…", on = false, dim = false, failed = false), slow.view(lamp))
    assertEquals(slow, slow.tap(lamp, 4_000)) // nothing to turn round
    assertEquals("Sending…", slow.answered(lamp, id, HaReply.LOST, 5_000).view(lamp).status)
    // Home Assistant said yes: On is what was asked for and accepted.
    val done = slow.answered(lamp, id, HaReply.DONE, 5_000)
    assertEquals("On", done.view(lamp).status)
    assertEquals("On", done.tick(lamp, 9_000).view(lamp).status)
  }

  @Test
  fun `a request that hangs is said to be on its way while it hangs`() = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "off")) }
    var now = 0L
    val tiles = HaTileRunner(0, house, pause = {}, time = { now })
    tiles.readAll(listOf(lamp))
    val hang = CompletableDeferred<Unit>()
    house.onSend = { hang.await(); house.put(state(lamp, "on")); HaReply.DONE }
    val tap = launch { tiles.tap(lamp) }
    yield()
    assertEquals("On", tiles.status(lamp))
    now = 3_000
    withTimeout(10_000) { while (tiles.status(lamp) != "Sending…") delay(20) }
    hang.complete(Unit)
    tap.join()
    assertEquals("On", tiles.status(lamp))
  }

  @Test
  fun `an accepted toggle that changed nothing says so, a cover says nothing`() {
    for ((id, raw, says) in listOf(Triple("climate.example", "heat", "No change"), Triple("cover.example", "open", "Open"))) {
      val before = HaTileTruth().startRead().let { it.read(id, it.clock, state(id, raw)) }
      val tapped = before.tap(id, 0)
      val sent = tapped.answered(id, tapped.sending(id)!!, HaReply.DONE, 0).startRead()
      assertEquals(says, sent.read(id, sent.clock, state(id, raw), lastLook = true).view(id).status)
    }
  }

  @Test
  fun `a cover that moves after a lost reply can be tapped again at once`() {
    val cover = "cover.example"
    val closed = HaTileTruth().startRead().let { it.read(cover, it.clock, state(cover, "closed")) }
    val tapped = closed.tap(cover, 0)
    val lost = tapped.answered(cover, tapped.sending(cover)!!, HaReply.LOST, 4_000).tick(cover, 4_000).startRead()
    assertEquals("Sending…", lost.view(cover).status)
    val moving = lost.read(cover, lost.clock, state(cover, "opening"))
    assertEquals("Opening", moving.view(cover).status)
    assertTrue(moving.tap(cover, 5_000).sending(cover) != null)
  }

  @Test
  fun `a round that overtakes the last look does not leave the tap pending`() = runBlocking {
    val cover = "cover.example"
    val house = FakeHouse().apply { put(state(cover, "closed")); onSend = { HaReply.LOST } }
    val said = mutableListOf<String>()
    var now = 0L
    lateinit var tiles: HaTileRunner
    tiles = HaTileRunner(0, house, pause = { said += tiles.status(cover); now += it }, time = { now })
    tiles.readAll(listOf(cover))
    var looks = 0
    house.beforeAnswer = {
      if (++looks == HaTileRunner.LOOKS_AFTER_MS.size) {
        house.beforeAnswer = {}
        tiles.readAll(listOf(cover)) // begins later, ends first
      }
    }
    tiles.tap(cover)
    assertEquals("No answer", said.last())
    assertEquals("Closed", tiles.status(cover))
    assertTrue(tiles.truth.tap(cover, now).sending(cover) != null)
  }

  @Test
  fun `a player asked to go off is not off while paused`() {
    val player = "media_player.example"
    val playing = HaTileTruth().startRead().let { it.read(player, it.clock, state(player, "playing")) }
    val tapped = playing.tap(player, 0)
    val sent = tapped.answered(player, tapped.sending(player)!!, HaReply.DONE, 0).startRead()
    fun ends(raw: String) = sent.read(player, sent.clock, state(player, raw), lastLook = true).view(player).status
    assertEquals("Didn't switch", ends("paused"))
    assertEquals("Idle", ends("idle"))
    assertEquals("Standby", ends("standby"))
    assertEquals("Off", ends("off"))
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
    assertFalse("so the empty card doesn't offer locks", HA_CARD_OFFER.contains("lock", ignoreCase = true))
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

  @Test
  fun `a tile that comes back into view starts as unknown, the ones that stayed keep their state`() = runBlocking {
    val other = "light.other"
    val house = FakeHouse().apply { put(state(lamp, "on")); put(state(other, "on")) }
    val tiles = HaTileRunner(0, house, pause = {})
    tiles.shows(listOf(lamp, other))
    tiles.readAll(listOf(lamp, other))
    tiles.shows(listOf(lamp))
    tiles.shows(listOf(lamp, other))
    assertEquals("On", tiles.status(lamp))
    assertEquals("—", tiles.status(other))
    assertFalse(tiles.truth.view(other).on)
    house.put(state(other, "off"))
    tiles.readAll(listOf(lamp, other))
    assertEquals("Off", tiles.status(other))
  }

  @Test
  fun `an answer that was asked for before the tile left does not count when it is back`() {
    val asked = HaTileTruth().showing(listOf(lamp)).startRead()
    val back = asked.showing(emptyList()).showing(listOf(lamp))
    assertEquals("—", back.read(lamp, asked.clock, state(lamp, "on")).view(lamp).status)
    val again = back.startRead()
    assertEquals("On", again.read(lamp, again.clock, state(lamp, "on")).view(lamp).status)
  }

  @Test
  fun `a look at a tile that has left keeps nothing for its return`() {
    val gone = HaTileTruth().showing(listOf(lamp)).showing(emptyList()).startRead()
    val seen = gone.read(lamp, gone.clock, state(lamp, "on"))
    assertEquals("—", seen.showing(listOf(lamp)).view(lamp).status)
  }

  @Test
  fun `the tiles on view are still the ones that count after a change of connection`() {
    val moved = HaTileTruth(1).showing(listOf(lamp)).forConnection(2).startRead()
    assertEquals("On", moved.read(lamp, moved.clock, state(lamp, "on")).view(lamp).status)
    assertEquals("—", moved.read("light.other", moved.clock, state("light.other", "on")).view("light.other").status)
  }

  @Test
  fun `a tap whose tile leaves meanwhile ends quietly`() = runBlocking {
    val house = FakeHouse().apply { put(state(lamp, "off")) }
    val tiles = HaTileRunner(0, house, pause = {})
    tiles.shows(listOf(lamp))
    tiles.readAll(listOf(lamp))
    val answer = CompletableDeferred<HaReply>()
    house.onSend = { answer.await() }
    val tap = launch { tiles.tap(lamp) }
    yield()
    tiles.shows(emptyList())
    answer.complete(HaReply.REFUSED)
    withTimeout(5_000) { tap.join() }
    tiles.shows(listOf(lamp))
    assertEquals("—", tiles.status(lamp))
    assertEquals(listOf("on $lamp"), house.sent)
  }
}
