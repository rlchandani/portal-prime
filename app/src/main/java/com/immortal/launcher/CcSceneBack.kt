/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject

/**
 * What the Undo of the last scene puts back (pure, unit tested): [ids], as they were [before] it. What the household
 * switched itself since the scene started ([chosen]) is theirs and stays as it is. Home Assistant's own snapshot holds
 * everything or nothing, so once something was switched the rest goes back by the states this Portal had.
 */
internal data class CcSceneBack(val ids: List<String>, val before: Map<String, CcEntity>, val chosen: Set<String> = emptySet()) {
  /** The household switched [id], and with a group everything in it. */
  fun chose(id: String): CcSceneBack = copy(chosen = chosen + moves(id))

  /** The call for the Undo; null when nothing is left to put back. */
  fun call(): CcCall? {
    if (ids.none { id -> moves(id).any { it in chosen } }) return CcCalls.undoScene()
    val left = ids.flatMap { rest(it, emptySet()) }.distinct().mapNotNull { before[it] }.filterNot { it.unavailable }
    if (left.isEmpty()) return null
    val states = JSONObject().apply { left.forEach { put(it.id, JSONObject(it.attrs).put("state", it.state)) } }
    return CcCall("scene", "apply", null, mapOf("entities" to states), label = "Undone")
  }

  /** [id] itself, or of a group with something chosen in it the members that weren't. */
  private fun rest(id: String, above: Set<String>): List<String> = when {
    id in chosen || id in above -> emptyList()
    moves(id).none { it in chosen } -> listOf(id)
    else -> before[id]?.members.orEmpty().flatMap { rest(it, above + id) }
  }

  private fun moves(id: String): Set<String> {
    var all = setOf(id)
    var next = all
    while (next.isNotEmpty()) {
      next = next.flatMap { before[it]?.members.orEmpty() }.toSet() - all
      all = all + next
    }
    return all
  }
}
