package com.immortal.launcher

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class SettingsSyncStoreTest {
  private val known = setOf("theme", "level")
  private val wellFormed: (String, Any?) -> Any? = { k, v -> v.takeIf { k in known } }

  private fun rec(key: String, value: Any, counter: Long) = SyncRecord(key, value, SyncVersion(counter, "dev-A"), 5L)

  @Test
  fun theLedgerRoundTrips() {
    val ledger = SyncLedger(
        phase = SyncPhase.SYNCED, clock = 9, records = mapOf("theme" to rec("theme", "dark", 9)),
        lastKnown = mapOf("theme" to "dark", "level" to 3),
        peers = mapOf("dev-B" to SyncPeer("dev-B", "Family", 100, 90)),
        pending = PendingAdopt("dev-B", "Family", mapOf("level" to rec("level", 4, 2))),
        lastSyncAt = 90, adoptedFrom = "Office")
    assertEquals(ledger, SettingsSyncStore.decode(SettingsSyncStore.encode(ledger).toString(), wellFormed))
  }

  @Test
  fun keysThatAreNoLongerHouseholdAreDroppedOnLoad() {
    val ledger = SyncLedger(phase = SyncPhase.SYNCED, records = mapOf("gone" to rec("gone", 1, 1), "theme" to rec("theme", "x", 2)),
        lastKnown = mapOf("gone" to 1))
    val back = SettingsSyncStore.decode(SettingsSyncStore.encode(ledger).toString(), wellFormed)!!
    assertEquals(setOf("theme"), back.records.keys)
    assertTrue(back.lastKnown.isEmpty())
  }

  @Test
  fun aDamagedRecordOrPeerCostsOnlyItselfAndTheTextIsKept() {
    val ledger = SyncLedger(phase = SyncPhase.SYNCED, clock = 9, records = mapOf("theme" to rec("theme", "Secret", 7)),
        lastKnown = mapOf("theme" to "Secret"), peers = mapOf("dev-B" to SyncPeer("dev-B", "Family", 100, 90)), lastSyncAt = 90)
    assertEquals(SavedRows.Read(listOf(ledger), false), SettingsSyncStore.read(SettingsSyncStore.encode(ledger).toString(), wellFormed))
    val o = SettingsSyncStore.encode(ledger)
    o.getJSONArray("records").put(JSONObject().put("key", "level").put("value", 4)) // no version: never offered to a peer
    o.getJSONArray("peers").put(JSONObject().put("name", "Half"))
    o.remove("clock")
    val prefs = ScreensaverTestPrefs(mapOf("ledger" to o.toString()))
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.getSharedPreferences("immortal_settings_sync", Context.MODE_PRIVATE)).thenReturn(prefs)
    Mockito.mockStatic(Log::class.java).use {
      assertEquals("Still joined, and its next change is newer than its records", ledger.copy(clock = 7),
          SettingsSyncStore.load(context, wellFormed))
    }
    assertEquals(o.toString(), prefs.getString("ledger_damaged", null))
    assertTrue("immortal_settings_sync" to "ledger" in SavedRows.PLACES)
    SettingsSyncStore.clear(context)
    assertTrue("Left the household: nothing of it stays", prefs.all.isEmpty())
  }

  @Test
  fun aClockBehindItsOwnRecordsIsMovedUpToThem() {
    val ledger = SyncLedger(phase = SyncPhase.SYNCED, clock = 2, records = mapOf("theme" to rec("theme", "dark", 7)),
        lastKnown = mapOf("theme" to "dark"))
    val back = SettingsSyncStore.decode(SettingsSyncStore.encode(ledger).toString(), wellFormed)!!
    assertEquals(7L, back.clock)
    val (_, changed) = SettingsSyncEngine.detectLocal(back, mapOf("theme" to "light"), "dev-B", 9L)
    assertEquals("The next change wins", 8L, changed.single().version.counter)
    assertEquals(9L, SettingsSyncStore.decode(SettingsSyncStore.encode(ledger.copy(clock = 9)).toString(), wellFormed)!!.clock)
  }

  @Test
  fun aRestoreIsMarkedOnDiskUntilTheNextLedgerIsSaved() {
    val prefs = ScreensaverTestPrefs(mapOf("ledger" to "{}"))
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.getSharedPreferences("immortal_settings_sync", Context.MODE_PRIVATE)).thenReturn(prefs)
    assertNull(SettingsSyncStore.restoringLedger(context))
    SettingsSyncStore.markRestoring(context, "")
    assertEquals("waited for the disk", 1, prefs.commitCount)
    assertEquals("a backup without a ledger is marked too", "", SettingsSyncStore.restoringLedger(context))
    SettingsSyncStore.save(context, SyncLedger())
    assertNull(SettingsSyncStore.restoringLedger(context))
    prefs.failCommits = true
    assertTrue(runCatching { SettingsSyncStore.markRestoring(context, "{}") }.isFailure)
  }

  @Test
  fun anUnreadableLedgerStartsOver() {
    assertNull(SettingsSyncStore.decode("{", wellFormed))
    assertEquals(SyncPhase.JOINING, SettingsSyncStore.decode("{}", wellFormed)!!.phase)
  }
}
