/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import org.json.JSONObject

/**
 * Which peer Portals actually wake: the last time each one's signed wake claim arrived ([WakeArbitration] broadcasts a
 * claim on every wake, alone or not). Arbitration only waits its window when some peer has claimed within
 * [HORIZON_MS]: discovered-but-silent Portals (wake off) can never claim, so waiting on them only slowed every
 * "Hey Jarvis" by ~190 ms (Family trace, 2026-12-20). A newly enabled peer's first claim makes it count again; until
 * then the worst case is one wake both Portals open. Portal-local SharedPreferences, ids and times only.
 */
internal object WakePeerLog {
  const val HORIZON_MS = 14L * 86_400_000L
  private const val PREFS = "hearthpane_wake_peers"
  private const val KEY = "lastClaim"

  /** True when any peer claimed a wake within [HORIZON_MS] of [now] (a later stamp = clock moved back: still counts). */
  fun anyRecent(lastClaim: Map<String, Long>, now: Long): Boolean = lastClaim.values.any { now - it <= HORIZON_MS }

  /** A new map with [peerId]'s claim at [at]; [lastClaim] is untouched. Blank ids are ignored. */
  fun seen(lastClaim: Map<String, Long>, peerId: String, at: Long): Map<String, Long> =
      if (peerId.isBlank()) lastClaim else lastClaim + (peerId to at)

  @Synchronized fun record(context: Context, peerId: String, at: Long = System.currentTimeMillis()) {
    val next = seen(load(context), peerId, at)
    val json = JSONObject().apply { next.forEach { (id, t) -> put(id, t) } }
    prefs(context).edit().putString(KEY, json.toString()).apply()
  }

  fun anyRecent(context: Context, now: Long = System.currentTimeMillis()): Boolean = anyRecent(load(context), now)

  private fun load(context: Context): Map<String, Long> = runCatching {
    val json = JSONObject(prefs(context).getString(KEY, null) ?: return emptyMap())
    json.keys().asSequence().associateWith { json.getLong(it) }
  }.getOrDefault(emptyMap())

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
