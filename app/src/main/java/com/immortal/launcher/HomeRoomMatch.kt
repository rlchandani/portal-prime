/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Forgiving room-name matching for Jarvis's household control (pure, unit tested). The household
 * names a room the way they think of it ("the guest bathroom", "washroom") and this folds it onto
 * the Home Assistant area the Portal actually knows ("Guest Bath") by matching *tokens* rather than
 * exact contiguous phrases, and by folding a small set of bathroom synonyms. Generic space-words
 * ("room", "area", "the") never identify a room on their own. Used by [CcHomeCommand] and shared
 * with [com.immortal.launcher.jarvis.RoomMatch] so the two matchers fold the same way.
 */
internal object HomeRoomMatch {
  /** Space-words that never name a room by themselves. */
  private val GENERIC = setOf("room", "area", "the", "a", "an", "my", "home", "house", "floor")

  /** One-word room synonyms folded onto a single token, applied to both what was said and the area name. */
  private val SYNONYMS = mapOf(
      "bathroom" to "bath", "washroom" to "bath", "restroom" to "bath",
      "lavatory" to "bath", "loo" to "bath", "toilet" to "bath", "wc" to "bath",
  )

  /** Multi-word room phrases folded before tokenizing, so dropping a generic word ("room") can't lose them. */
  private val PHRASES = listOf("powder room" to "bath", "rest room" to "bath", "half bath" to "bath", "full bath" to "bath")

  private const val MIN_TOKEN = 2

  /** [text] (already lowercase, space-separated words) with room synonyms and synonym phrases folded. */
  fun foldSynonyms(text: String): String {
    var s = text
    for ((from, to) in PHRASES) s = s.replace(from, to)
    return s.split(" ").joinToString(" ") { SYNONYMS[it] ?: it }.trim()
  }

  /** The significant, synonym-folded tokens of a room/area name; empty when it is all generic words. */
  fun tokens(name: String): List<String> =
      foldSynonyms(CcHomeCommand.normalize(name)).split(" ").filter { it.length >= MIN_TOKEN && it !in GENERIC }

  /** The words a [normalized] request mentions, synonym-folded, as a set (generic words kept; they never hurt). */
  fun requestTokens(normalized: String): Set<String> =
      foldSynonyms(normalized).split(" ").filter { it.isNotEmpty() }.toSet()

  /** True when every token of the room name is present in the request — the household referred to that room. */
  fun matches(roomTokens: List<String>, request: Set<String>): Boolean =
      roomTokens.isNotEmpty() && roomTokens.all { it in request }
}
