/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.SyncRig.Companion.HI
import com.immortal.launcher.SyncRig.Companion.rec
import com.immortal.launcher.SyncRig.Companion.synced
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A restore writes old household settings here: they must not win over what the other Portals have now. */
class SettingsSyncRestoreTest {
  private val me = FakeSyncHost.SELF
  /** When the backup was made the volume was 40; since then this Portal set 55, and every Portal has it. */
  private val then = synced(rec("chime.volume", 40, 5), rec("theme", "dark", 3))
  private val since = synced(rec("chime.volume", 55, 9, me), rec("theme", "dark", 3))
  private val old = mapOf("chime.volume" to 40, "theme" to "dark")
  private fun text(l: SyncLedger) = SettingsSyncStore.encode(l).toString()

  private fun rig(ledger: SyncLedger = since) =
      SyncRig(ledger.records.mapValues { it.value.value }).apply { host.stored = ledger }.start()

  private fun SyncRig.restore(values: Map<String, Any> = old) { settings.values = settings.values + values }

  /** Every look for local changes there is, and what it told the others. */
  private fun SyncRig.lookAgain(): List<String> {
    core.noteLocalChange(); timers.fire(); core.worker.execute { core.detect() }
    return sentOf(SettingsSyncWire.CHANGED_TYPE).map { it.getString("key") }
  }

  /** Another Portal, on since the backup, exchanges with us: what we send it, and what we take. */
  private fun SyncRig.meet(others: SyncLedger = since): SyncLedger {
    val ours = SettingsSyncWire.parsePayload(core.handlePeer(HI, payload("Living", false, *others.records.values.toTypedArray())))!!
    return SettingsSyncEngine.mergeAll(others, ours.records, core.wellFormed).ledger
  }

  @Test fun oldSettingsAreNoChangesAndTheNewerOnesComeBack() {
    val r = rig()
    r.core.restoring(text(then)) { r.restore() }
    assertEquals("restored for now", 40, r.settings.values["chime.volume"])
    assertEquals(rec("chime.volume", 40, 5), r.core.ledger.records["chime.volume"])
    assertTrue(r.lookAgain().isEmpty())
    assertEquals("the others keep theirs", since.records, r.meet().records)
    assertEquals(55, r.settings.values["chime.volume"])
    assertEquals(since.records, r.core.ledger.records)
  }

  @Test fun aLookDuringTheRestoreWaitsForItsEnd() {
    val r = rig()
    r.core.restoring(text(then)) {
      r.restore(mapOf("chime.volume" to 40))
      assertTrue(r.lookAgain().isEmpty())
      r.changed(HI, rec("clock.face", "neon", 10))
      assertEquals("nor is a setting taken in between", "classic", r.settings.values["clock.face"])
      r.restore()
    }
    assertEquals("neon", r.settings.values["clock.face"])
    assertTrue(r.lookAgain().isEmpty())
    assertEquals(55, r.meet().records["chime.volume"]?.value)
  }

  @Test fun aBackupWithoutALedgerOverwritesNothingEither() {
    for (backup in listOf(null, "", "{}", "not json")) {
      val r = rig()
      r.core.restoring(backup) { r.restore() }
      assertEquals(SyncPhase.SYNCED, r.core.ledger.phase)
      assertTrue(r.lookAgain().isEmpty())
      assertEquals("$backup", since.records, r.meet().records)
      assertEquals(55, r.settings.values["chime.volume"])
    }
  }

  @Test fun killedDuringTheRestoreTheNextStartSettlesIt() {
    for (backup in listOf(text(then), null)) {
      val first = rig()
      val onDisk = ArrayList<Pair<SyncLedger?, String?>>()
      first.core.restoring(backup) { first.restore(); onDisk += first.host.stored to first.host.restoring }
      assertNull("settled, nothing left to do", first.host.restoring)
      val (ledger, mark) = onDisk.single()
      assertEquals(since, ledger)
      val r = SyncRig(old).apply { host.stored = ledger; host.restoring = mark }.start()
      assertNull(r.host.restoring)
      assertEquals(40, r.settings.values["chime.volume"])
      assertTrue(r.lookAgain().isEmpty())
      assertEquals(since.records, r.meet().records)
      assertEquals(55, r.settings.values["chime.volume"])
    }
  }

  @Test fun aRestoreBeforeTheSyncStartsIsSettledByTheStart() {
    val r = SyncRig(mapOf("chime.volume" to 55, "theme" to "dark")).apply { host.stored = since }
    r.core.restoring(text(then)) { r.restore() }
    assertEquals("not replaced by an empty one", since, r.host.stored)
    r.start()
    assertTrue(r.lookAgain().isEmpty())
    assertEquals(since.records, r.meet().records)
  }

  @Test fun withoutAnotherPortalTheRestoredValuesStay() {
    for (backup in listOf(text(then), null)) {
      val r = rig()
      r.core.restoring(backup) { r.restore() }
      r.lookAgain()
      assertEquals(40, r.settings.values["chime.volume"])
      val again = SyncRig(r.settings.values).apply { host.stored = r.host.stored }.start()
      assertEquals("also after a restart", 40, again.settings.values["chime.volume"])
    }
  }

  @Test fun aChangeAfterTheRestoreWins() {
    val r = rig()
    r.core.restoring(text(then)) { r.restore() }
    r.restore(mapOf("chime.volume" to 30))
    assertEquals(listOf("chime.volume"), r.lookAgain())
    assertEquals("after every version sent before", 10L, r.core.ledger.records["chime.volume"]?.version?.counter)
    assertEquals(30, r.meet().records["chime.volume"]?.value)
  }

  @Test fun aChangeMadeJustBeforeTheRestoreIsStillSent() {
    val r = rig()
    r.restore(mapOf("theme" to "light"))
    r.core.restoring(text(then)) { r.restore() }
    val sent = r.sentOf(SettingsSyncWire.CHANGED_TYPE).single()
    assertEquals("theme" to "light", sent.getString("key") to sent.getString("value"))
    assertEquals("dark", r.settings.values["theme"])
    assertEquals(3L, r.core.ledger.records["theme"]?.version?.counter)
  }

  @Test fun aFailedRestoreThatWasPutBackChangesNoRecord() {
    // One value only a newer version knows: kept in the ledger, not applied here.
    val before = synced(rec("chime.volume", 55, 9, me), rec("clock.face", "hologram", 4), known = mapOf("clock.face" to "classic"))
    val r = SyncRig(mapOf("chime.volume" to 55)).apply { host.stored = before }.start()
    val fault = runCatching {
      r.core.restoring<Unit>(text(then)) { r.restore(); r.restore(mapOf("chime.volume" to 55, "theme" to "light")); error("disk full") }
    }.exceptionOrNull()
    assertEquals("disk full", fault?.message)
    assertEquals(before.records, r.core.ledger.records)
    assertNull(r.host.restoring)
    assertTrue(r.lookAgain().isEmpty())
  }

  @Test fun aNewlyInstalledPortalIsBackInItsHouseholdAndTakesTheNewerOnes() {
    val r = SyncRig().start()
    r.core.restoring(text(then)) { r.restore() }
    assertEquals(SyncPhase.SYNCED, r.core.ledger.phase)
    assertEquals(since.records, r.meet().records)
    assertEquals(55, r.settings.values["chime.volume"])
  }

  @Test fun aNewlyInstalledPortalWithoutALedgerStillAsks() {
    val r = SyncRig().start()
    r.core.restoring(null) { r.restore() }
    r.core.handlePeer(HI, r.payload("Living", false, *since.records.values.toTypedArray()))
    assertEquals(SyncPhase.JOINING, r.core.ledger.phase)
    assertEquals("Living", r.status.value.adoptFrom)
  }

  @Test fun anOffPassedOnToOlderPortalsKeepsItsNewestVersion() {
    fun off(v: Long) = mapOf("wake" to rec("wake", false, v))
    val l = SettingsSyncEngine.restored(since.copy(records = since.records + off(8)), then.copy(records = then.records + off(2)),
        FakeSyncSettings(old).values)
    assertEquals(8L, l.records["wake"]?.version?.counter)
  }
}
