/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.WakeRelayHouse.Companion.KEY
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Several Portals on one bus: real sync cores, messages delivered one at a time. */
internal class WakeRelayHouse {
  /** A Portal before the per-Portal switch: the wake key is a household setting, on by default, and it obeys it. */
  class OldSettings(var wake: Boolean = true) : SyncSettings {
    override fun read() = mapOf<String, Any>(KEY to wake)
    override fun apply(values: Map<String, Any>): Set<String> {
      wake = values[KEY] as? Boolean ?: return emptySet()
      return setOf(KEY)
    }
    override fun defaults() = mapOf<String, Any>(KEY to true)
    override fun wellFormed(key: String, raw: Any?): Any? = (raw as? Boolean)?.takeIf { key == KEY }
    override fun validate(key: String, raw: Any?) = wellFormed(key, raw)
    override fun siblingKeys(keys: Collection<String>) = keys.filter { it == KEY }.toSet()
  }

  inner class Node(val id: String, val settings: SyncSettings, ledger: SyncLedger?) {
    val host = FakeSyncHost().also { it.id = id; it.lan = "10.0.0.${nodes.size + 10}"; it.stored = ledger }
    var online = true
    val core: SettingsSyncCore = SettingsSyncCore(settings, host, { type, body -> bus.addLast(Triple(this, type, body)); online },
        { to, _, body -> nodes.first { it.host.lan == to }.takeIf { it.online && online }?.core?.handlePeer(id, body) },
        FakeSyncTimers(), RecordingSyncLog(), { now }, TrampolineExecutor(), TrampolineExecutor(),
        MutableStateFlow(SettingsSyncStatus()), AtomicBoolean(false))

    fun start() = apply { core.bind(); core.start() }
    fun record() = core.ledger.records[KEY]
    val wake get() = (settings as OldSettings).wake
    /** Someone uses the old household switch. */
    fun turn(on: Boolean) { (settings as OldSettings).wake = on; core.worker.execute { core.detect() } }
  }

  var now = 1_000_000L
  private val nodes = ArrayList<Node>()
  private val bus = ArrayDeque<Triple<Node, String, JSONObject>>()
  /** Every value of the key that was ever put on the wire by an updated Portal. */
  val sentByUpdated = ArrayList<Any>()
  private var nonce = 0

  fun old(id: String, wake: Boolean = true, ledger: SyncLedger? = null) = Node(id, OldSettings(wake), ledger).also { nodes += it }
  fun updated(id: String, portal: PrefsPortal = PrefsPortal(), ledger: SyncLedger? = null) =
      Node(id, CatalogSyncSettings(portal.context), ledger).also { nodes += it }

  fun settle() {
    repeat(ROUNDS) {
      nodes.filter { it.online }.forEach { n -> n.core.worker.execute { n.core.detect(); n.core.signal() } }
      var budget = MESSAGES
      while (bus.isNotEmpty() && budget-- > 0) deliver(bus.removeFirst())
      assertTrue("the household never settles", bus.isEmpty())
      nodes.filter { it.settings !is OldSettings }.forEach { n -> n.record()?.let { sentByUpdated += it.value } }
    }
  }

  private fun deliver(sent: Triple<Node, String, JSONObject>) {
    val (from, type, body) = sent
    if (!from.online) return
    if (type == SettingsSyncWire.CHANGED_TYPE && from.settings !is OldSettings && body.optString("key") == KEY) sentByUpdated += body.get("value")
    nodes.filter { it !== from && it.online }.forEach { to ->
      val m = HouseholdMessage(type, from.id, now, "n${nonce++}", body)
      to.core.worker.execute { if (type == SettingsSyncWire.CHANGED_TYPE) to.core.onChanged(m) else to.core.onSignal(m) }
    }
  }

  companion object {
    const val KEY = "jarvis.wakeOnScreens"
    private const val ROUNDS = 4
    private const val MESSAGES = 500

    fun ledger(vararg records: SyncRecord, clock: Long = records.maxOfOrNull { it.version.counter } ?: 0L) =
        SyncLedger(phase = SyncPhase.SYNCED, clock = clock, records = records.associateBy { it.key })
    fun wake(on: Boolean, counter: Long, by: String, ts: Long = 1L) = SyncRecord(KEY, on, SyncVersion(counter, by), ts)
  }
}

/**
 * An older Portal wakes by default and only the household's Off keeps it quiet. Updated Portals no longer use that
 * value, but must go on handing the Off over, whoever wrote it and however late the older Portal comes back.
 */
class WakeOffRelayTest {
  private val house = WakeRelayHouse()
  private fun ledger(vararg r: SyncRecord, clock: Long = r.maxOfOrNull { it.version.counter } ?: 0L) = WakeRelayHouse.ledger(*r, clock = clock)
  private fun wake(on: Boolean, counter: Long, by: String, ts: Long = 1L) = WakeRelayHouse.wake(on, counter, by, ts)

  @Test fun anOfflineOlderPortalLearnsOffFromAnUpdatedOne() {
    val updated = house.updated("kitchen", ledger = ledger(wake(false, 7, "family"))).start()
    val office = house.old("office", ledger = ledger()).start()
    house.settle()
    assertFalse(office.wake)
    assertEquals("the record is passed on as it was", SyncVersion(7, "family"), updated.record()?.version)
  }

  @Test fun offTravelsFromOldThroughUpdatedToOld() {
    val first = house.old("living", ledger = ledger()).start()
    val updated = house.updated("kitchen", ledger = ledger(clock = 3)).start()
    house.settle()
    first.turn(false)
    house.settle()
    first.online = false
    val office = house.old("office", ledger = ledger()).start()
    house.settle()
    assertFalse(office.wake)
    assertEquals(false, updated.record()?.value)
  }

  @Test fun aMissingRecordIsMadeAgainSoOlderPortalsStillLearnOff() {
    val updated = house.updated("kitchen", ledger = ledger(clock = 41)).start()
    val office = house.old("office", ledger = ledger()).start()
    house.settle()
    assertFalse(office.wake)
    assertEquals(false, updated.record()?.value)
    assertTrue("after everything seen so far", updated.record()!!.version.counter > 41)
  }

  @Test fun aNewOlderPortalStillJoiningLearnsOff() {
    house.updated("kitchen", ledger = ledger(clock = 5)).start()
    val office = house.old("office").start()
    house.settle()
    assertFalse(office.wake)
  }

  @Test fun anUpdatedPortalThatFoundsOrJoinsAHouseholdHoldsOffToo() {
    val a = house.updated("a").start()
    val b = house.updated("b").start()
    house.settle()
    val office = house.old("office", ledger = ledger()).start()
    house.settle()
    assertFalse(office.wake)
    assertEquals(false, a.record()?.value)
    assertEquals(a.record(), b.record())
  }

  @Test fun anOlderPortalsOnIsDroppedAndAnsweredWithANewerOffWhateverTheClocksSay() {
    for ((counter, ts) in listOf(1L to 9_999_999_999L, 8L to 1L, 5_000L to 1L, 7L to 5L)) {
      val house = WakeRelayHouse()
      val updated = house.updated("kitchen", ledger = ledger(wake(false, 7, "family"))).start()
      val office = house.old("office", ledger = ledger(wake(true, counter, "office", ts))).start()
      house.settle()
      assertFalse("on at $counter", office.wake)
      assertEquals(false, updated.record()?.value)
      assertEquals("both hold one record", updated.record()?.version, office.record()?.version)
      assertTrue("no On ever left an updated Portal", house.sentByUpdated.all { it == false })
    }
  }

  @Test fun atTheSameCountTheHigherDeviceDoesNotKeepOn() {
    for (office in listOf("a-office", "z-office")) {
      val house = WakeRelayHouse()
      house.updated("kitchen", ledger = ledger(wake(false, 7, "kitchen"))).start()
      val old = house.old(office, ledger = ledger(wake(true, 7, office))).start()
      house.settle()
      assertFalse(office, old.wake)
    }
  }

  @Test fun turningItOnAtAnOlderPortalLaterIsUndoneAndTwoUpdatedPortalsAgree() {
    val a = house.updated("kitchen", ledger = ledger(wake(false, 7, "family"))).start()
    val b = house.updated("bedroom", ledger = ledger(wake(false, 7, "family"))).start()
    val office = house.old("office", ledger = ledger()).start()
    house.settle()
    office.turn(true)
    house.settle()
    assertFalse(office.wake)
    assertEquals(a.record(), b.record())
    assertEquals(a.record()?.version, office.record()?.version)
    assertTrue(house.sentByUpdated.all { it == false })
  }

  @Test fun anUpdatedPortalNeverReadsOrAppliesIt() {
    val portal = PrefsPortal()
    val updated = house.updated("kitchen", portal, ledger(wake(false, 7, "family"))).start()
    house.old("office", ledger = ledger(wake(true, 9, "office"))).start()
    house.settle()
    assertFalse(KEY in updated.settings.read())
    assertFalse(KEY in updated.core.ledger.lastKnown)
    assertNull(updated.settings.validate(KEY, false))
    assertEquals(0, portal.prefs("hearthpane_wake_here").writeCount)
    assertEquals(0, portal.prefs("hearthpane_jarvis_wake").writeCount)
  }

  @Test fun theStoredLedgerKeepsOffAndLosesOn() {
    fun reload(on: Boolean): SyncLedger? {
      val c = PrefsPortal().context
      SettingsSyncStore.save(c, ledger(wake(on, 7, "family")))
      return SettingsSyncStore.load(c, CatalogSyncSettings(c)::wellFormed)
    }
    assertEquals(false, reload(false)?.records?.get(KEY)?.value)
    assertNull(reload(true)?.records?.get(KEY))
    assertEquals("a later Off still orders after it", 7L, reload(true)?.clock)
  }
}
