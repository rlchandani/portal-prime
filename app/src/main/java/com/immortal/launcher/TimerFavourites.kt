/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.text.Normalizer
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** A named timer started by hand on this Portal's Home, and how many times. */
internal data class TimerFavourite(val name: String, val durationMs: Long, val uses: Int) {
  /** Two spellings ("pasta", "Pasta ") are one timer; another length is another timer. */
  val key: Pair<String, Long> get() = TimerFavourites.spelling(name) to durationMs
}

/**
 * Which named timers become a chip on Home: those started at least [MIN_USES] times. Lists are kept
 * newest start first, so equal counts need no clock. Pure (TimerFavouritesTest); saved by [TimerFavouritesConfig].
 */
internal object TimerFavourites {
  const val MIN_USES = 2
  const val MAX_CHIPS = 3
  /** Named timers remembered, chips included. */
  const val MAX_KEPT = 30
  private const val NAME = "name"
  private const val DURATION = "ms"
  private const val USES = "uses"

  fun spelling(name: String): String =
      Normalizer.normalize(DinnerWire.cleanName(name).orEmpty(), Normalizer.Form.NFC).lowercase(Locale.ROOT)

  /** [used] after one more start. A timer without a name of its own has nothing to type again and isn't counted. */
  fun started(used: List<TimerFavourite>, name: String, durationMs: Long): List<TimerFavourite> {
    val clean = DinnerWire.cleanName(name) ?: return used
    if (spelling(clean) == spelling(SharedTimer.DEFAULT_NAME) || !validLength(durationMs)) return used
    val once = TimerFavourite(clean, durationMs, 1)
    val before = used.firstOrNull { it.key == once.key }
    val others = used.filterNot { it.key == once.key }
    // Full: the least used one goes, of those the oldest.
    val kept = if (others.size < MAX_KEPT) others else others - others.asReversed().minBy { it.uses }
    return listOf(once.copy(uses = (before?.uses ?: 0).coerceAtMost(Int.MAX_VALUE - 1) + 1)) + kept
  }

  fun removed(used: List<TimerFavourite>, gone: TimerFavourite): List<TimerFavourite> = used.filterNot { it.key == gone.key }

  /** Most used first; of equally used ones the last started. */
  fun chips(used: List<TimerFavourite>): List<TimerFavourite> =
      used.filter { it.uses >= MIN_USES }.sortedByDescending { it.uses }.take(MAX_CHIPS)

  /** [now] with the chips of [before] in their old places, so a second tap never lands on another timer. */
  fun inPlace(before: List<TimerFavourite>, now: List<TimerFavourite>): List<TimerFavourite> {
    val byKey = now.associateBy { it.key }
    val stayed = before.mapNotNull { byKey[it.key] }
    val stayedKeys = stayed.map { it.key }.toSet()
    return stayed + now.filterNot { it.key in stayedKeys }
  }

  /** "10 min", "1 h 30 min", "45 s". */
  fun length(durationMs: Long): String {
    val seconds = durationMs / 1_000L
    return listOf(seconds / 3_600L to "h", seconds / 60L % 60L to "min", seconds % 60L to "s")
        .filter { it.first > 0L }.joinToString(" ") { "${it.first} ${it.second}" }
  }

  fun encode(used: List<TimerFavourite>): String = JSONArray().also { array ->
    used.forEach { array.put(JSONObject().put(NAME, it.name).put(DURATION, it.durationMs).put(USES, it.uses)) }
  }.toString()

  /** A damaged timer costs only itself: it is whole or left out. Of two that are the same the first counts. */
  fun read(raw: String?): SavedRows.Read<TimerFavourite> {
    val found = SavedRows.read(raw) { entry ->
      TimerFavourite(entry.getString(NAME), entry.getLong(DURATION), entry.getInt(USES)).takeIf(::valid)
    }
    val used = found.rows.distinctBy { it.key }
    return SavedRows.Read(used, found.damaged || used.size < found.rows.size)
  }

  private fun valid(one: TimerFavourite) =
      one.name.isNotBlank() && one.name == DinnerWire.cleanName(one.name) && validLength(one.durationMs) && one.uses > 0

  private fun validLength(durationMs: Long) = durationMs in SharedTimer.MIN_DURATION_MS..SharedTimer.MAX_DURATION_MS
}
