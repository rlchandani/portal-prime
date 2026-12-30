/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.memory

import com.immortal.launcher.SavedRows
import org.json.JSONArray
import org.json.JSONObject

/**
 * What was asked to be forgotten but is still in a sealed file, because that couldn't be read or written. Kept in a
 * small file that needs no key, so a restart doesn't bring it back: scope tokens, fact ids and times only. Each part is
 * applied to its file when that is read, and goes once the file is stored without it. Immutable; pure.
 */
internal data class MemoryRemovals(
    /** Scopes whose whole profile is to go, and when that was asked. */
    val profiles: Map<MemoryScope, Long> = emptyMap(),
    /** Single forgotten facts by id, and when. */
    val facts: Map<MemoryScope, Map<String, Long>> = emptyMap(),
    /** Scopes to drop from the usage counts. */
    val usage: Set<MemoryScope> = emptySet(),
    /** Scopes to drop from the chip feedback. */
    val feedback: Set<MemoryScope> = emptySet(),
    /** Not null: every file is to go, except these (without their suffix), which were written since. */
    val wiped: Set<String>? = null,
) {
  val isEmpty: Boolean get() = this == NONE

  /** The scopes whose profile has something to go. */
  val inProfiles: Set<MemoryScope> get() = profiles.keys + facts.keys

  fun concerns(scope: MemoryScope): Boolean = scope in inProfiles || scope in usage || scope in feedback

  /** Whether the file [name] is only waiting to be deleted, so what it has doesn't count. */
  fun awaitsWipe(name: String): Boolean = wiped != null && name !in wiped

  /** [scope]'s profile forgotten at [atMs]. */
  fun withProfile(scope: MemoryScope, atMs: Long) = copy(profiles = profiles + (scope to atMs), facts = facts - scope)

  /** The person changed [scope]'s profile from [before] to [after]: notes what they forgot, or took back with Undo. */
  fun changed(scope: MemoryScope, before: MemoryProfile, after: MemoryProfile): MemoryRemovals {
    val waiting = facts[scope].orEmpty()
    val old = suppressed(before)
    val unseen = waiting.filterKeys { it !in old } // the file they are in wasn't read yet
    val pending = unseen + suppressed(after).filter { (id, atMs) -> id in waiting || old[id] != atMs }
    val asked = profiles[scope]
    val undone = asked != null && before.forgotAllMs == asked && after.forgotAllMs != asked
    return copy(profiles = if (undone) profiles - scope else profiles,
        facts = if (pending.isEmpty()) facts - scope else facts + (scope to pending))
  }

  /** [stored], as read from its file, without what is to go. */
  fun applied(stored: MemoryProfile): MemoryProfile {
    val asked = profiles[stored.scope]
    // With this very tombstone the file was written after all, and only this note is old.
    val left = if (asked == null || stored.forgotAllMs == asked) stored else MemoryLearner.forgotAll(stored.scope, asked)
    return facts[stored.scope].orEmpty().entries.fold(left) { p, (id, atMs) -> MemoryLearner.forget(p, setOf(id), atMs) }
  }

  /** [scope]'s profile was stored without what was to go. */
  fun profileStored(scope: MemoryScope) = copy(profiles = profiles - scope, facts = facts - scope).written(scope.token)

  fun usageStored() = copy(usage = emptySet()).written(USAGE)

  fun feedbackStored() = copy(feedback = emptySet()).written(FEEDBACK)

  private fun written(name: String) = if (wiped == null) this else copy(wiped = wiped + name)

  /** These and [newer] ones, noted before these could be read. */
  operator fun plus(newer: MemoryRemovals): MemoryRemovals {
    val kept = facts - newer.profiles.keys
    return MemoryRemovals(profiles + newer.profiles,
        (kept.keys + newer.facts.keys).associateWith { kept[it].orEmpty() + newer.facts[it].orEmpty() },
        usage + newer.usage, feedback + newer.feedback, newer.wiped ?: wiped)
  }

  fun encode(): String {
    val root = JSONObject().put("v", VERSION)
    root.put("profiles", JSONObject().apply { profiles.forEach { (scope, atMs) -> put(scope.token, atMs) } })
    root.put("facts", JSONObject().apply {
      facts.forEach { (scope, ids) ->
        put(scope.token, JSONObject().apply { ids.forEach { (id, atMs) -> put(id, atMs) } })
      }
    })
    root.put("usage", JSONArray().apply { usage.forEach { put(it.token) } })
    root.put("feedback", JSONArray().apply { feedback.forEach { put(it.token) } })
    if (wiped != null) root.put("wiped", JSONArray().apply { wiped.forEach { put(it) } })
    return root.toString()
  }

  companion object {
    /** The names of the two files that aren't a scope's. */
    const val USAGE = "usage"
    const val FEEDBACK = "foryou"
    private const val VERSION = 1
    private val NONE = MemoryRemovals()

    /** The removals in [text]; of a damaged one those that can still be read. */
    fun read(text: String): SavedRows.Read<MemoryRemovals> {
      val members = SavedRows.readMembers(text) { it }
      val root = JSONObject().apply { members.rows.forEach { (name, value) -> put(name, value) } }
      if (root.optInt("v") != VERSION) return SavedRows.Read(emptyList(), damaged = true)
      return SavedRows.Read(listOf(removals(root)), members.damaged)
    }

    private fun removals(root: JSONObject): MemoryRemovals {
      val facts = root.optJSONObject("facts") ?: JSONObject()
      return MemoryRemovals(
          profiles = byScope(times(root.optJSONObject("profiles"))),
          facts = byScope(names(facts).associateWith { times(facts.optJSONObject(it)) }),
          usage = scopes(strings(root.optJSONArray("usage"))),
          feedback = scopes(strings(root.optJSONArray("feedback"))),
          wiped = root.optJSONArray("wiped")?.let { strings(it).toSet() },
      )
    }

    private fun suppressed(p: MemoryProfile): Map<String, Long> =
        p.facts.filter { it.state == MemoryFact.State.SUPPRESSED }.associate { it.id to it.stateMs }

    private fun names(o: JSONObject): List<String> = o.keys().asSequence().toList()

    private fun times(o: JSONObject?): Map<String, Long> =
        if (o == null) emptyMap() else names(o).associateWith { o.optLong(it) }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    private fun scopes(tokens: List<String>): Set<MemoryScope> = tokens.mapNotNull { MemoryScope.fromToken(it) }.toSet()

    private fun <T> byScope(byToken: Map<String, T>): Map<MemoryScope, T> =
        byToken.entries.mapNotNull { (token, value) -> MemoryScope.fromToken(token)?.let { it to value } }.toMap()
  }
}
