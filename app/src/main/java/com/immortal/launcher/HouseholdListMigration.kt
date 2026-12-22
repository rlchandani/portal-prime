/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Update day (README Q3, recommended): each Portal's old local To-do list merges into the one
 * household list. Item ids derive from the text, so "Eggs" on both Portals becomes one item once
 * the replicas sync; [HouseholdItem.migratedFrom] remembers which Portals had it for the one-time
 * "Your two To-do lists are now one" dialog. The old [TodoStore] data is left untouched.
 */
internal object HouseholdListMigration {
  data class Summary(val title: String, val body: String)
  /** 7 November 2026, 13:40 Pacific: the commit that added [migrate]. No release before it could have run it. */
  const val SHIPPED_MS = 1_794_087_651_000L
  private val SPACE = Regex("\\s+")

  fun migrate(state: HouseholdListState, todos: List<TodoStore.TodoItem>, portal: String, nowMs: Long): HouseholdListState =
      todos.fold(state) { s, todo ->
        val text = cleaned(todo.text) ?: return@fold s
        val existing = s.liveByText(text)
        if (existing != null) {
          if (portal in existing.migratedFrom) s
          else HouseholdListState(s.items + (existing.id to existing.copy(migratedFrom = existing.migratedFrom + portal)))
        } else {
          val at = todo.createdMs.takeIf { it in 1..nowMs } ?: nowMs
          HouseholdListOps.add(s, text, portal, at, migratedFrom = setOf(portal), done = todo.done).state
        }
      }

  /**
   * Items added to the old list after [migrate] ran. When that was isn't recorded, but nothing older than [SHIPPED_MS]
   * can be one, nor anything older than the newest item it is known to have carried over: those were on the household
   * list and have been removed there since, so they stay gone. A text typed again later counts from its first time, or
   * it would hide what was typed in between. An item
   * the household removed after it was typed stays gone too; one already on the list, renamed or not, isn't doubled.
   */
  fun migrateLate(state: HouseholdListState, todos: List<TodoStore.TodoItem>, portal: String, nowMs: Long): HouseholdListState {
    fun idOf(todo: TodoStore.TodoItem) = cleaned(todo.text)?.let(HouseholdListText::idFor)
    val carried = todos.filter { todo -> idOf(todo)?.let { state.items[it] }?.migratedFrom?.contains(portal) == true }
    val firstTyped = carried.groupBy(::idOf).values.map { same -> same.minOf { it.createdMs } }
    val migratedUpTo = maxOf(SHIPPED_MS, firstTyped.maxOrNull() ?: SHIPPED_MS)
    val late = todos.filter { todo ->
      val held = idOf(todo)?.let { state.items[it] }
      todo.createdMs > migratedUpTo && (held == null || (!held.alive && (held.removal?.stamp?.at ?: 0L) < todo.createdMs))
    }
    return migrate(state, late, portal, nowMs)
  }

  private fun cleaned(text: String): String? =
      HouseholdListText.clean(text.trim().replace(SPACE, " ").take(HouseholdListText.MAX_TEXT))

  /** Copy for the one-time dialog, or null when nothing was migrated. */
  fun summary(state: HouseholdListState): Summary? {
    val migrated = state.live().filter { it.migratedFrom.isNotEmpty() }
    if (migrated.isEmpty()) return null
    val portals = migrated.flatMap { it.migratedFrom }.distinct().sorted()
    val counts = portals.map { p -> p to migrated.count { p in it.migratedFrom } }
    fun items(n: Int) = if (n == 1) "1 item" else "$n items"
    if (portals.size == 1) {
      val (p, n) = counts.single()
      return Summary("Your To-do list is now the household list",
          "$p had ${items(n)}. They’re on the household list now, shared with every Portal and Portal Toolkit on your phones.")
    }
    val had = counts.mapIndexed { i, (p, n) -> if (i == 0) "$p had ${items(n)}" else "$p had $n" }
    val dups = migrated.filter { it.migratedFrom.size > 1 }.map { it.text.value }.sorted()
    val dupLine = when (dups.size) {
      0 -> ""
      1 -> " ${dups[0]} was on both, so it’s there once."
      else -> " ${dups.joinToString(", ")} were on both, so they’re there once."
    }
    val title = if (portals.size == 2) "Your two To-do lists are now one" else "Your To-do lists are now one"
    return Summary(title, "${joinAnd(had)}. They’re all on the household list now.$dupLine It syncs with Portal Toolkit on your phones too.")
  }

  private fun joinAnd(parts: List<String>): String =
      if (parts.size <= 1) parts.joinToString("") else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
}
