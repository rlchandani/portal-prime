/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Household keys an updated Portal no longer uses but older ones still obey ([SyncSettings.relayOff]): "Hey Jarvis on
 * Hearthpane screens" is on by default there, and only the household's Off keeps such a Portal quiet when it comes
 * back. An updated Portal keeps and passes on the Off, never applies it, and never holds, makes or sends an On: an On
 * from an older Portal is answered with a newer Off. Pure.
 */
internal object SettingsSyncRelay {
  /** The shape check for a relayed key: only a plain Off exists. */
  fun wellFormed(raw: Any?): Any? = (raw as? Boolean)?.takeIf { !it }

  /**
   * [ledger] with an Off for every one of [keys]: made if it is missing, and written again, after everything seen so
   * far, when [incoming] holds anything else that would win over it. Returns the new records too, to be announced.
   */
  fun hold(ledger: SyncLedger, keys: Set<String>, incoming: Collection<SyncRecord>, self: String, now: Long): Pair<SyncLedger, List<SyncRecord>> {
    if (ledger.phase != SyncPhase.SYNCED) return ledger to emptyList()
    val made = keys.mapNotNull { key ->
      val held = ledger.records[key]?.version
      val pushed = incoming.filter { it.key == key && it.value != false && SettingsSyncEngine.validVersion(it) }.maxOfOrNull { it.version }
      if (held != null && (pushed == null || pushed < held)) return@mapNotNull null
      val after = maxOf(ledger.clock, held?.counter ?: 0L, pushed?.counter ?: 0L)
      SyncRecord(key, false, SyncVersion(minOf(after + 1, SettingsSyncEngine.MAX_COUNTER), self), now)
    }
    if (made.isEmpty()) return ledger to made
    return ledger.copy(records = ledger.records + made.associateBy { it.key },
        clock = maxOf(ledger.clock, made.maxOf { it.version.counter })) to made
  }
}
