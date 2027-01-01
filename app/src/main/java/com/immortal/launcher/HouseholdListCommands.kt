/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * What a tap on this Portal does to the list, and the toast it shows (with an optional Undo).
 * Pure: the screen applies the returned state through [HouseholdListStore.update].
 */
internal class HouseholdListCommands(private val by: String, private val online: () -> Boolean) {
  /**
   * What takes a tap back. The stamps are the ones that tap wrote: when the entry carries others by
   * now, somebody changed it meanwhile (often on another Portal) and Undo leaves their change alone.
   */
  sealed class Undo {
    data class SetDone(val id: String, val done: Boolean, val wrote: Stamp) : Undo()
    data class Remove(val id: String, val wroteText: Stamp, val wroteDone: Stamp) : Undo()
    data class Restore(val ids: List<String>) : Undo()
    data class Rename(val id: String, val text: String, val wrote: Stamp) : Undo()
    /** One tap that did several things is also taken back with one. */
    data class Several(val steps: List<Undo>) : Undo()
  }

  /** [clearDone]: the message offers "Clear done", which asks before it clears. */
  data class Feedback(val text: String, val undo: Undo? = null, val clearDone: Boolean = false)
  data class Result(val state: HouseholdListState, val feedback: Feedback, val focusId: String? = null)

  private fun same(s: HouseholdListState, text: String = "") = Result(s, Feedback(text))

  /** The list takes nothing new: nothing was changed, and nothing goes by itself. */
  private fun full(s: HouseholdListState, text: String = fullText(s)) =
      Result(s, Feedback(text, clearDone = HouseholdListOps.isFull(s) && s.done().isNotEmpty()))

  private fun fullText(s: HouseholdListState): String = when {
    !HouseholdListOps.isFull(s) -> "The list is full. What was removed still takes up room for up to 30 days."
    s.done().isNotEmpty() -> "The list is full. “Clear done” makes room."
    else -> "The list is full. Remove something to make room."
  }

  private fun undoAdd(s: HouseholdListState, id: String): Undo =
      s.items.getValue(id).let { Undo.Remove(id, it.text.stamp, it.done.stamp) }

  private fun undoTick(s: HouseholdListState, id: String, done: Boolean): Undo =
      Undo.SetDone(id, done, s.items.getValue(id).done.stamp)

  fun add(s: HouseholdListState, raw: String, now: Long): Result {
    if (raw.isBlank()) return same(s, "Type something to add first.")
    val r = HouseholdListOps.add(s, raw, by, now, local = true)
    return when (val o = r.outcome) {
      is HouseholdListOps.Outcome.Applied -> {
        val text = r.state.items.getValue(o.id).text.value
        val tail = if (online()) "" else " Saved on this Portal. It syncs when the network is back."
        Result(r.state, Feedback("Added $text.$tail", undoAdd(r.state, o.id)), o.id)
      }
      is HouseholdListOps.Outcome.Duplicate -> Result(s, Feedback("${s.items.getValue(o.id).text.value} is already on the list."), o.id)
      is HouseholdListOps.Outcome.MovedBack ->
        Result(r.state, Feedback("Moved ${r.state.items.getValue(o.id).text.value} back to the list.", undoTick(r.state, o.id, true)), o.id)
      HouseholdListOps.Outcome.Full -> full(s)
      else -> same(s, "That’s too long for the list. Keep it under ${HouseholdListText.MAX_TEXT} characters.")
    }
  }

  /**
   * "Add 7 items" on the page "Used before": the names as they are ("salt, coarse" is one thing), each by
   * the rules of [add], with one sentence and one Undo for all. When some don't fit nothing changes and the
   * message names them, so they can be left out.
   */
  fun addPicked(s: HouseholdListState, names: List<String>, now: Long): Result {
    if (names.isEmpty()) return same(s)
    val refused = { left: List<String> -> "The list is full: no room for ${someOf(left)}. Nothing was added." }
    if (names.size > 1) return addAll(s, names, now, refused)
    return add(s, names.first(), now).let { if (it.focusId == null) full(s, refused(names)) else it }
  }

  /** "Rice", "Rice and Tea", "Rice, Tea and 3 more". */
  private fun someOf(names: List<String>): String = when {
    names.size > 2 -> "${names[0]}, ${names[1]} and ${names.size - 2} more"
    else -> names.joinToString(" and ")
  }

  /** All of [parts] or none; [refused] gets those the list has no room for. */
  private fun addAll(s: HouseholdListState, parts: List<String>, now: Long, refused: (List<String>) -> String): Result {
    var state = s
    val undo = mutableListOf<Undo>()
    val noRoom = mutableListOf<String>()
    var added = 0
    var back = 0
    var already = 0
    var firstId: String? = null
    // A new entry goes to the top, so the last part goes first: the list then reads as it was typed.
    for (part in parts.asReversed()) {
      val r = HouseholdListOps.add(state, part, by, now, local = true)
      state = r.state
      firstId = when (val o = r.outcome) {
        is HouseholdListOps.Outcome.Applied -> { added++; undo += undoAdd(state, o.id); o.id }
        is HouseholdListOps.Outcome.MovedBack -> { back++; undo += undoTick(state, o.id, true); o.id }
        is HouseholdListOps.Outcome.Duplicate -> { already++; o.id }
        else -> { noRoom += part; firstId }
      }
    }
    if (noRoom.isNotEmpty()) return full(s, refused(noRoom.asReversed()))
    if (undo.isEmpty()) return Result(s, Feedback("All ${parts.size} are already on the list."), firstId)
    val done = listOfNotNull(
        if (added > 0) "added ${if (added == 1) "1 item" else "$added items"}" else null,
        if (back > 0) "moved $back back to the list" else null,
        if (already > 0) "$already ${if (already == 1) "was" else "were"} already there" else null,
    ).joinToString(", ").replaceFirstChar { it.uppercaseChar() }
    val tail = if (online()) "" else " Saved on this Portal. It syncs when the network is back."
    return Result(state, Feedback("$done.$tail", Undo.Several(undo)), firstId)
  }

  fun toggle(s: HouseholdListState, id: String, now: Long): Result {
    val item = s.items[id]?.takeIf { it.alive } ?: return same(s)
    val wasDone = item.done.value
    val r = HouseholdListOps.setDone(s, id, !wasDone, by, now, local = true)
    val text = if (wasDone) "Put ${item.text.value} back on the list." else "Ticked ${item.text.value}."
    return Result(r.state, Feedback(text, undoTick(r.state, id, wasDone)))
  }

  fun remove(s: HouseholdListState, id: String, now: Long): Result {
    val item = s.items[id]?.takeIf { it.alive } ?: return same(s)
    return Result(HouseholdListOps.remove(s, id, by, now, local = true).state, Feedback("Removed ${item.text.value}.", Undo.Restore(listOf(id))))
  }

  fun clearDone(s: HouseholdListState, now: Long): Result {
    val ids = s.done().map { it.id }
    if (ids.isEmpty()) return same(s)
    val noun = if (ids.size == 1) "1 done item" else "${ids.size} done items"
    return Result(HouseholdListOps.clearDone(s, ids, by, now, local = true).state, Feedback("Cleared $noun.", Undo.Restore(ids)))
  }

  fun rename(s: HouseholdListState, id: String, raw: String, now: Long): Result {
    val item = s.items[id]?.takeIf { it.alive } ?: return same(s)
    if (raw.isBlank()) return same(s, "A name can’t be empty. Use Remove to take it off the list.")
    val r = HouseholdListOps.rename(s, id, raw, by, now, local = true)
    if (r.outcome == HouseholdListOps.Outcome.Invalid) return same(s, "That name is too long.")
    if (r.state === s) return same(s)
    val renamed = r.state.items.getValue(id).text
    return Result(r.state, Feedback("Renamed to ${renamed.value}.", Undo.Rename(id, item.text.value, renamed.stamp)))
  }

  fun useAlt(s: HouseholdListState, id: String, now: Long): Result {
    val r = HouseholdListOps.useAlt(s, id, by, now, local = true)
    return Result(r.state, Feedback("Kept “${r.state.items[id]?.text?.value.orEmpty()}”."))
  }

  fun keepName(s: HouseholdListState, id: String, now: Long): Result {
    val r = HouseholdListOps.keepName(s, id, by, now, local = true)
    return Result(r.state, Feedback("Kept “${r.state.items[id]?.text?.value.orEmpty()}”."))
  }

  /** "OK" on a kept-after-removal note: settles it for everyone. */
  fun acknowledgeKept(s: HouseholdListState, id: String, now: Long): Result =
      Result(HouseholdListOps.restore(s, id, by, now, local = true).state, Feedback(""))

  fun moveToTop(s: HouseholdListState, id: String, now: Long): Result {
    if (s.open().firstOrNull()?.id == id) return same(s)
    val r = HouseholdListOps.moveToTop(s, id, by, now, local = true)
    return if (r.state === s) same(s) else Result(r.state, Feedback("Moved to the top."))
  }

  /** Drag-to-reorder: puts [id] just before [beforeId] (null = the end of the open list). */
  fun moveBefore(s: HouseholdListState, id: String, beforeId: String?, now: Long): Result {
    val rest = s.open().filter { it.id != id }
    val idx = if (beforeId == null) rest.size else rest.indexOfFirst { it.id == beforeId }.takeIf { it >= 0 } ?: return same(s)
    val prev = rest.getOrNull(idx - 1)?.order?.value
    val next = rest.getOrNull(idx)?.order?.value
    val order = when {
      prev == null && next == null -> 0.0
      prev == null -> next!! - 1.0
      next == null -> prev + 1.0
      else -> (prev + next) / 2.0
    }
    return Result(HouseholdListOps.move(s, id, order, by, now, local = true).state, Feedback(""))
  }

  fun undo(s: HouseholdListState, undo: Undo, now: Long): Result {
    val steps = if (undo is Undo.Several) undo.steps else listOf(undo)
    var state = s
    var left = 0
    for (step in steps) {
      if (changedSince(state, step)) left++ else state = takeBack(state, step, now)
    }
    val text = when {
      left == 0 -> "Undone."
      left < steps.size -> "Undone, except for $left changed meanwhile."
      left == 1 -> "It was changed meanwhile, so it stays as it is."
      else -> "They were changed meanwhile, so they stay as they are."
    }
    return Result(state, Feedback(text))
  }

  /** An entry that is gone was not changed: there is simply nothing left to take back. */
  private fun changedSince(s: HouseholdListState, undo: Undo): Boolean = when (undo) {
    is Undo.SetDone -> s.items[undo.id]?.takeIf { it.alive }?.let { it.done.stamp != undo.wrote } ?: false
    is Undo.Remove -> s.items[undo.id]?.takeIf { it.alive }
        ?.let { it.text.stamp != undo.wroteText || it.done.stamp != undo.wroteDone } ?: false
    is Undo.Rename -> s.items[undo.id]?.takeIf { it.alive }?.let { it.text.stamp != undo.wrote } ?: false
    is Undo.Restore, is Undo.Several -> false
  }

  private fun takeBack(s: HouseholdListState, undo: Undo, now: Long): HouseholdListState = when (undo) {
    is Undo.SetDone -> HouseholdListOps.setDone(s, undo.id, undo.done, by, now, local = true).state
    is Undo.Remove -> HouseholdListOps.remove(s, undo.id, by, now, local = true).state
    is Undo.Restore -> undo.ids.fold(s) { acc, id -> HouseholdListOps.restore(acc, id, by, now, local = true).state }
    is Undo.Rename -> HouseholdListOps.rename(s, undo.id, undo.text, by, now, local = true).state
    is Undo.Several -> undo(s, undo, now).state
  }
}
