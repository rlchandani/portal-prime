/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Covers that say neither by their class nor by their name whether they are a blind or a door (pure, unit tested). Their
 * own tile moves them at once: whoever taps it sees which one it is. A scene or group that moves one asks, once: the yes
 * counts on every surface, for that scene or group and exactly those covers. In kids mode it is neither kept nor used.
 * Once one of them turns out to be a door the yes is deleted, so it can't come back with a class that goes missing.
 */
internal object CcUnclear {
  fun cover(e: CcEntity): Boolean = CcPolicy.unclearCover(e) && !CcPolicy.houseOpening(e)

  /** Everything the scene or group [e] moves, what is in its groups included. */
  private fun inside(e: CcEntity, entities: Map<String, CcEntity>): Set<String> {
    var all = emptySet<String>()
    var next = e.members.toSet()
    while (next.isNotEmpty()) {
      all = all + next
      next = next.flatMap { entities[it]?.members.orEmpty() }.toSet() - all
    }
    return all
  }

  /** The unclear covers [e] moves; [e] itself isn't one of them. */
  fun covers(e: CcEntity, entities: Map<String, CcEntity>): List<CcEntity> =
      inside(e, entities).mapNotNull { entities[it] }.filter(::cover).sortedBy { it.id }

  /**
   * How a yes to [e] is kept; null when unclear covers aren't all there is to ask about: a door or lock, or something
   * nobody knows, asks every time, so does a cover called a door, and what a script or button does was never part of the question.
   */
  fun yes(e: CcEntity, entities: Map<String, CcEntity>): String? {
    val covers = covers(e, entities)
    val more = inside(e, entities).any { it.substringBefore('.') in ANYTHING || it !in entities && (it.startsWith("cover.") || CcPolicy.plain(it)) }
    return if (covers.isEmpty() || more || covers.any(CcPolicy::saysDoor) || CcPolicy.asksEveryTime(e, entities)) null
    else "$PREFIX${e.id}=${covers.joinToString(",") { it.id }}"
  }

  /** What a question about [e] was about: when this is another one at the confirmation, the yes was to something else. */
  fun asked(e: CcEntity, entities: Map<String, CcEntity>): String =
      "${CcPolicy.asksEveryTime(e, entities)}:${covers(e, entities).joinToString(",") { it.id }}"

  /** [before], what the question about [e] was about ([asked]), isn't what it would be about now. */
  fun changed(e: CcEntity, before: String?, entities: Map<String, CcEntity>): Boolean = before != null && before != asked(e, entities)

  /** [key], one of the stored answers, is a [yes] from here. */
  fun isYes(key: String): Boolean = key.startsWith(PREFIX)

  /** [keys], the stored answers, without every [yes] about one of [doors]. */
  fun without(keys: Set<String>, doors: Set<String>): Set<String> = keys.filterNot { key ->
    isYes(key) && key.removePrefix(PREFIX).split('=', ',').any { it in doors }
  }.toSet()

  /** Those of [entities] known to be a door, gate or garage. */
  fun doors(entities: Iterable<CcEntity>): Set<String> = entities.filter(CcPolicy::houseOpening).map { it.id }.toSet()

  /**
   * "Home Assistant doesn't say whether Porch is a blind or a door. It asks only once." for the unclear cover [e], or
   * for those it moves; null when there are none, or a known door says more. [once]: a yes would be kept here.
   */
  fun question(e: CcEntity, entities: Map<String, CcEntity>, once: Boolean): String? {
    if (CcPolicy.asksEveryTime(e, entities)) return null
    val names = (if (cover(e)) listOf(e) else covers(e, entities)).map { it.name }
    if (names.isEmpty()) return null
    val more = names.size - NAMED
    val said = when {
      names.size == 1 -> "${names[0]} is a blind or a door"
      more > 0 -> "${names.take(NAMED).joinToString(", ")} and $more more are blinds or doors"
      else -> "${names.dropLast(1).joinToString(", ")} and ${names.last()} are blinds or doors"
    }
    return "Home Assistant doesn't say whether $said." + if (once && yes(e, entities) != null) " It asks only once." else ""
  }

  /**
   * Somebody who said "open the blinds" didn't name [e], so nobody knows it is meant: it waits for a tap, and so does a
   * group with such a cover, whatever was agreed to when it was named.
   */
  fun waitsUnnamed(e: CcEntity, call: CcCall, entities: Map<String, CcEntity>): Boolean =
      call.domain == "cover" && call.guard == CcGuard.NONE && call.service != "stop_cover" && (cover(e) || covers(e, entities).isNotEmpty())

  private const val PREFIX = "unclear:"
  private const val NAMED = 3
  private val ANYTHING = setOf("script", "automation", "scene", "button", "input_button", "group")
}
