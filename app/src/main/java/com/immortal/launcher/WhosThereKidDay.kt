/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What a child's own Home shows of today's chores and routines. Pure, so the tests read what the cards draw. */
internal object WhosThereKidDay {
  const val NO_CHORES = "No chores today. Free day!"
  const val ALL_DONE = "All done for today 🎉"
  const val WAITING = "Waiting for a parent"
  const val PARENT_SAID_YES = "Your parent has already said yes"
  const val ROUTINES_SHOWN = 3

  /** The chores row of the child called [name], or null when Chores has no such child (or not any more). */
  fun chores(state: ChoreState, day: Int, name: String): ChoreBoard.KidToday? =
      ChoreBoard.today(state, day).firstOrNull { sameName(it.kid.name, name) }

  /** Instead of the list when Chores has no child called [name]; [lost] = saved chores couldn't be read. */
  fun noChild(name: String, lost: Boolean): String =
      if (lost) "Some saved chores couldn't be read on this Portal. If $name is missing, add them in Portal Toolkit"
      else "Add $name to Chores in Portal Toolkit to see their jobs here"

  /** Keeps the order of one child's list for one day and one visit to Home; any of the three starts a new one. */
  class VisitOrder {
    private var key: Triple<String, Int, Int>? = null
    private var ids: List<String> = emptyList()

    fun arrange(kid: String, day: Int, visit: Int, items: List<ChoreBoard.Item>): List<ChoreBoard.Item> {
      val now = Triple(kid, day, visit)
      if (key != now) {
        key = now
        ids = WhosThereKidDay.order(items)
      }
      return WhosThereKidDay.arrange(items, ids)
    }
  }

  /** Chore ids as a visit starts: open ones first, then those waiting for a parent, then done. */
  fun order(items: List<ChoreBoard.Item>): List<String> = items.sortedBy(::group).map { it.chore.id }

  /**
   * [items] in the [order] the visit started with, so nothing moves under a finger after a tap. A chore that came
   * later goes to the end; one that is gone leaves no hole.
   */
  fun arrange(items: List<ChoreBoard.Item>, order: List<String>): List<ChoreBoard.Item> {
    val place = order.withIndex().associate { (i, id) -> id to i }
    return items.sortedBy { place[it.chore.id] ?: Int.MAX_VALUE }
  }

  /** The line above the list. A chore that waits for a parent is neither "to do" nor "done". */
  fun summary(items: List<ChoreBoard.Item>): String {
    val open = items.count { !it.done }
    return when {
      items.isEmpty() -> NO_CHORES
      open > 0 -> "$open to do"
      items.any { it.waiting } -> WAITING
      else -> ALL_DONE
    }
  }

  /** How many of [total] rows are below the last one that is completely in view ([lastWhole], -1 for none). */
  fun hiddenBelow(total: Int, lastWhole: Int): Int = (total - 1 - lastWhole).coerceIn(0, maxOf(total, 0))

  /** What TalkBack says for a chore. */
  fun spoken(item: ChoreBoard.Item): String {
    val stars = if (item.chore.stars == 1) "1 star" else "${item.chore.stars} stars"
    val state = when {
      item.waiting -> "waiting for a parent"
      item.done -> "done"
      else -> "to do"
    }
    return "${item.chore.title}, $stars, $state"
  }

  /** Runs a chore tap; what to tell the child when it didn't save, or null when it did. [onProblem] is for the log. */
  fun tapMessage(onProblem: (String, Exception?) -> Unit = { _, _ -> }, toggle: () -> ChoreResult): String? {
    val outcome = try {
      Result.success(toggle())
    } catch (e: Exception) {
      onProblem("failed", e)
      Result.failure(e)
    }
    val refused = (outcome.getOrNull() as? ChoreResult.Refused)?.code
    if (refused != null) onProblem("refused: $refused", null)
    // The only tick a tap can't take back is one a parent approved, maybe on the phone a moment ago.
    if (refused == "invalid_state") return PARENT_SAID_YES
    return ChoreTapFeedback.message(outcome)
  }

  /** One routine row; [live] = it is the one running now, so a tap can bring it back. */
  data class RoutineRow(val routine: Routine, val status: RoutineSchedule.Status, val done: Int, val live: Boolean) {
    val count: String get() = "$done of ${routine.cards.size}"
  }

  const val ROW_PADDING_DP = 20
  const val COUNT_SP = 24

  /** What the widest "2 of 5" at the end of the rows leaves for the line under the name. */
  fun statusRoomDp(rows: List<RoutineRow>, rowWidthDp: Float, fontScale: Float): Float =
      rowWidthDp - 2 * ROW_PADDING_DP - (rows.maxOfOrNull { RoutineTakeoverLayout.widthDp(it.count, COUNT_SP, fontScale) } ?: 0f)

  /**
   * The routines for the child called [name] that matter most at [nowMs]: the running one, then what still starts
   * today, then what ended today (latest first), then the coming days.
   */
  fun routines(doc: RoutineDoc, runs: Map<String, RoutineRun>, nowMs: Long, name: String, use24: Boolean): List<RoutineRow> {
    val kid = doc.kids.firstOrNull { sameName(it.name, name) }
    val todays = runs.filterValues { it.day == RoutineDates.day(nowMs) }
    val active = RoutineSchedule.active(todays)?.rid
    return doc.routines.filter { r -> r.enabled && (r.kids.isEmpty() || (kid != null && kid.id in r.kids)) }
        .map { it to place(it, todays, nowMs) }
        .sortedWith(compareBy({ it.second.rank }, { it.second.time }, { it.first.start }))
        .take(ROUTINES_SHOWN)
        .map { (r, _) ->
          val key = if (kid != null && r.kids.size > 1) kid.id else RoutineRunLogic.ALL
          RoutineRow(r, RoutineSchedule.widgetStatus(r, todays, nowMs, use24),
              done = todays[r.id]?.let { RoutineRunLogic.doneCount(r, it, key) } ?: 0, live = r.id == active)
        }
  }

  private enum class Rank { RUNNING, LATER_TODAY, ENDED_TODAY, OTHER_DAY, NEVER }
  private data class Place(val rank: Rank, val time: Long)

  private fun place(r: Routine, runs: Map<String, RoutineRun>, nowMs: Long): Place {
    val today = RoutineDates.day(nowMs)
    val run = runs[r.id]
    if (run?.status == RunStatus.RUNNING) return Place(Rank.RUNNING, run.startMs)
    if (run != null) return Place(Rank.ENDED_TODAY, -(run.endedAtMs ?: nowMs))
    val next = RoutineSchedule.nextOccurrence(r, runs, nowMs) ?: return Place(Rank.NEVER, 0L)
    return Place(if (next.day == today) Rank.LATER_TODAY else Rank.OTHER_DAY, next.startMs)
  }

  private fun group(item: ChoreBoard.Item): Int = when {
    item.waiting -> 1
    item.done -> 2
    else -> 0
  }

  private fun sameName(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)
}
