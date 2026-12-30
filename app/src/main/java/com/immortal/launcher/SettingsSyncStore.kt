/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Persists the [SyncLedger] as one JSON string in `immortal_settings_sync`. It holds household
 * settings values only — secrets and device-local keys never reach the ledger, because only
 * catalog keys are recorded (see [com.immortal.launcher.settings.SettingsSyncCatalog]).
 */
internal object SettingsSyncStore {
  internal const val PREFS = "immortal_settings_sync"
  internal const val KEY = "ledger"
  /** The backup's ledger while a restore writes settings. In one file with [KEY], so both change together. */
  internal const val RESTORING = "restoring"

  /** Once per start; a damaged ledger is kept aside before anything is saved over it ([SavedRows]). */
  fun load(context: Context, wellFormed: (String, Any?) -> Any?): SyncLedger? {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    SavedRows.keepDamagedText(prefs, KEY, "SettingsSync", { read(it, wellFormed) })
    return prefs.getString(KEY, null)?.let { decode(it, wellFormed) }
  }

  fun save(context: Context, ledger: SyncLedger) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putString(KEY, encode(ledger).toString()).remove(RESTORING).apply()
  }

  /** On disk when this returns: the app may be killed at any time after it. */
  fun markRestoring(context: Context, backupLedger: String) {
    val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(RESTORING, backupLedger).commit()
    if (!stored) throw IllegalStateException("settings ledger not stored")
  }

  fun restoringLedger(context: Context): String? =
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(RESTORING, null)

  private const val ADOPT_CARD_DISMISSED = "adopt_card_dismissed"

  fun adoptCardDismissed(context: Context): Boolean =
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ADOPT_CARD_DISMISSED, false)

  fun setAdoptCardDismissed(context: Context, on: Boolean) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (prefs.getBoolean(ADOPT_CARD_DISMISSED, false) != on) prefs.edit().putBoolean(ADOPT_CARD_DISMISSED, on).apply()
  }

  fun clear(context: Context) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    prefs.edit().remove(KEY).remove(RESTORING).apply()
    SavedRows.dropKept(prefs, KEY)
  }

  fun encode(l: SyncLedger): JSONObject {
    val known = JSONObject()
    l.lastKnown.forEach { (k, v) -> known.put(k, v) }
    val peers = JSONArray()
    l.peers.values.forEach { peers.put(JSONObject().put("id", it.id).put("name", it.name).put("seen", it.seenAt).put("synced", it.syncedAt)) }
    return JSONObject().put("v", 1).put("phase", l.phase.name).put("clock", l.clock)
        .put("records", records(l.records.values)).put("known", known).put("peers", peers)
        .put("lastSyncAt", l.lastSyncAt)
        .apply { l.adoptedFrom?.let { put("adoptedFrom", it) } }
        .apply {
          l.pending?.let { p ->
            put("pending", JSONObject().put("fromId", p.fromId).put("fromName", p.fromName).put("records", records(p.records.values)))
          }
        }
  }

  /** The stored ledger with anything that is no longer a household key dropped, or null if unreadable. */
  fun decode(text: String, wellFormed: (String, Any?) -> Any?): SyncLedger? = read(text, wellFormed).rows.firstOrNull()

  /**
   * [decode] (one row, or none) and whether something was lost. A damaged record or peer costs only itself: a record is
   * whole or left out, and a left out one comes back from the other Portals.
   */
  fun read(text: String?, wellFormed: (String, Any?) -> Any?): SavedRows.Read<SyncLedger> {
    if (text == null) return SavedRows.Read(emptyList(), damaged = false)
    val o = try { JSONObject(text) } catch (_: JSONException) { return SavedRows.Read(emptyList(), damaged = true) }
    val phase = SyncPhase.entries.firstOrNull { it.name == o.optString("phase") }
    val known = o.optJSONObject("known")
    val lastKnown = buildMap {
      known?.keys()?.forEach { k -> wellFormed(k, known.opt(k))?.let { put(k, it) } }
    }
    val peers = rows(o.optJSONArray("peers")) {
      SyncPeer(it.getString("id"), it.optString("name", "Portal"), it.optLong("seen"), it.optLong("synced"))
    }
    val records = rows(o.optJSONArray("records"), SettingsSyncWire::parseRecord)
    val merged = SettingsSyncEngine.mergeAll(SyncLedger(), records.rows, wellFormed).ledger
    val waiting = o.optJSONObject("pending")
    val from = waiting?.optString("fromId")?.takeIf { it.isNotEmpty() }
    val offered = rows(waiting?.optJSONArray("records"), SettingsSyncWire::parseRecord)
    val pending = from?.let {
      PendingAdopt(it, waiting.optString("fromName", "Portal"),
          SettingsSyncEngine.mergeAll(SyncLedger(), offered.rows, wellFormed).ledger.records)
          .takeIf { p -> p.records.isNotEmpty() }
    }
    // Without its clock, or with one that is damaged, this Portal's next change must still count as newer than its records.
    val clock = (o.opt("clock") as? Number)?.toLong()
    val ledger = SyncLedger(phase ?: SyncPhase.JOINING, maxOf(clock ?: 0L, merged.clock).coerceIn(0L, SettingsSyncEngine.MAX_COUNTER),
        merged.records, lastKnown, peers.rows.associateBy { it.id }, pending, o.optLong("lastSyncAt"),
        o.optString("adoptedFrom").takeIf { it.isNotBlank() })
    val damaged = phase == null || clock == null || known == null || !o.has("records") || records.damaged || peers.damaged ||
        offered.damaged || (o.has("pending") && from == null)
    return SavedRows.Read(listOf(ledger), damaged)
  }

  private fun <T : Any> rows(arr: JSONArray?, row: (JSONObject) -> T?): SavedRows.Read<T> = SavedRows.read(arr?.toString(), row)

  private fun records(list: Collection<SyncRecord>): JSONArray =
      JSONArray().apply { list.sortedBy { it.key }.forEach { put(SettingsSyncWire.recordJson(it)) } }
}
