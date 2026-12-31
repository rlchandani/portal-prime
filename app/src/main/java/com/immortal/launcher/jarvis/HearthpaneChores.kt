/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.BriefingCopy
import com.immortal.launcher.ChoreBoard
import com.immortal.launcher.ChoreState
import com.immortal.launcher.WhosThereContent
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * `hearthpane.chores` for Jarvis: "what is still to do today?" → today's open chores, for one child or all, and what
 * waits for a parent's OK; or this week's stars. From [ChoreBoard], which the Chores card draws, so both always agree.
 *
 * Read only: a voice can't show that it is a parent's, so nothing is ticked off or approved here. Waiting for a parent
 * is neither open nor done and is said apart. Arguments are untrusted (model output); no answer repeats them. Pure
 * apart from its seams.
 */
internal class HearthpaneChores(
    private val state: () -> ChoreState,
    /** Today as the card counts it. */
    private val today: () -> Int,
    /** Some saved chores couldn't be read; asked only where a child, or all of a child's chores for today, are missing. */
    private val lost: () -> Boolean,
    /** Guest mode is on. */
    private val guests: () -> Boolean,
    /** The Chores card is on this Portal's Home, for guests too: they never hear more than they can see. */
    private val onHome: () -> Boolean,
    /** The person whose own Home is showing, by name, for "what do I still have to do?". */
    private val me: () -> String? = { null },
) {
  fun invoke(argsJson: String?): JSONObject {
    val args = try { JSONObject(argsJson ?: "{}") } catch (_: JSONException) { return error("arguments must be a JSON object") }
    return runCatching { answer(args) }.getOrElse { error("chores unavailable") }
  }

  private fun answer(args: JSONObject): JSONObject {
    val guests = guests()
    if (guests && !onHome()) return reply("I can't tell that in guest mode.")
    val s = state()
    val day = today()
    val board = ChoreBoard.today(s, day)
    if (board.isEmpty()) return if (lost()) reply(LOST)
        else JSONObject().put("ok", true).put("children", JSONArray())
            .put("message", "No chores are set up yet. Kids and chores are added in Portal Toolkit on the phone.")
    val said = (args.opt("child") as? String)?.trim()?.lowercase().orEmpty()
    val rows = if (said in EVERYONE) board else called(board, if (said in ME) me().orEmpty() else said)
    if (rows.isEmpty()) return JSONObject().put("ok", false).put("needs_child", true).put("message",
        (if (said in ME) "I can't tell which child is asking." else "There's no child by that name in Chores.") +
            " Ask which one: ${HearthpaneLists.spoken(board.map { it.kid.name })}." + if (lost()) " $LOST" else "")
    val message = if ((args.opt("stars") as? Boolean) == true) rows.joinToString(" ") { stars(it) }
        else todays(rows, all = said in EVERYONE) + (if (guests) "" else earlier(s, day, rows)) +
            if (rows.any { it.items.isEmpty() } && lost()) " $LOST" else ""
    return JSONObject().put("ok", true).put("children", JSONArray(rows.map(::json))).put("message", message)
  }

  /** By the whole name, else by the first name when only one child has it. */
  private fun called(board: List<ChoreBoard.KidToday>, said: String): List<ChoreBoard.KidToday> {
    val name = said.trim().lowercase()
    if (name.isEmpty()) return emptyList()
    return board.filter { it.kid.name.trim().lowercase() == name }.ifEmpty {
      listOfNotNull(board.filter { it.kid.name.trim().lowercase().substringBefore(' ') == name.substringBefore(' ') }.singleOrNull())
    }
  }

  private fun todays(rows: List<ChoreBoard.KidToday>, all: Boolean): String {
    if (all) when {
      rows.all { it.items.isEmpty() } -> return "No chores today."
      rows.all { ChoreBoard.stand(it.items) in setOf(ChoreBoard.Stand.FREE, ChoreBoard.Stand.DONE) } -> return "All of today's chores are done."
    }
    // A chore for anyone stands with every child on the card; said once.
    val anyone = rows.flatMap { it.items }.filter { !it.done && it.chore.kid == null }.distinctBy { it.chore.id }
    val lines = rows.filter { !all || it.items.isNotEmpty() }.mapNotNull(::own)
    return (lines + listOfNotNull(if (anyone.isEmpty()) null else "For anyone: ${titles(anyone)}.")).joinToString(" ")
  }

  /** How one child's day stands, without the open chores that anyone can do. */
  private fun own(row: ChoreBoard.KidToday): String? {
    val name = row.kid.name
    val open = row.items.filter { !it.done && it.chore.kid != null }
    val waiting = row.items.filter { it.waiting }
    val first = when {
      row.items.isEmpty() -> "$name has no chores today."
      open.isNotEmpty() -> "Still to do for $name: ${titles(open)}."
      ChoreBoard.stand(row.items) == ChoreBoard.Stand.DONE -> "$name has done all of today's chores."
      row.items.any { it.done || it.chore.kid != null } -> "Nothing of $name's own is left to do."
      else -> null
    }
    val second = if (waiting.isEmpty()) null else "Waiting for a parent's OK: ${titles(waiting)}."
    return listOfNotNull(first, second).joinToString(" ").ifEmpty { null }
  }

  /** Ticks of days before that still wait: the parent's list on the phone has them, the card's row for today not. */
  private fun earlier(s: ChoreState, day: Int, rows: List<ChoreBoard.KidToday>): String {
    val kids = rows.map { it.kid.id }.toSet()
    val n = ChoreBoard.pending(s).count { it.day < day && it.kid in kids }
    return if (n == 0) "" else " From earlier days, ${BriefingCopy.plural(n, "chore")} still ${if (n == 1) "waits" else "wait"} for a parent's OK."
  }

  private fun stars(row: ChoreBoard.KidToday): String {
    val w = row.week
    val reward = w.reward.takeIf { it.isNotBlank() }?.let { ": ${WhosThereContent.sharedTitle(it)}" }.orEmpty()
    val have = BriefingCopy.plural(w.stars, "star")
    val first = when {
      w.reached -> "${row.kid.name} has $have this week and has reached the goal of ${w.goal}$reward."
      w.goal > 0 -> "${row.kid.name} has $have of ${w.goal} this week$reward."
      else -> "${row.kid.name} has $have this week."
    }
    return first + if (w.pending == 0) "" else " ${w.pending} more ${if (w.pending == 1) "waits" else "wait"} for a parent's OK."
  }

  private fun titles(items: List<ChoreBoard.Item>): String {
    val all = items.map(::title)
    return HearthpaneLists.spoken(if (all.size > MAX_READ) all.take(MAX_READ) + "${all.size - MAX_READ} more" else all)
  }

  private fun title(item: ChoreBoard.Item) = WhosThereContent.sharedTitle(item.chore.title)

  private fun json(row: ChoreBoard.KidToday): JSONObject {
    fun list(keep: (ChoreBoard.Item) -> Boolean) = JSONArray(row.items.filter(keep).map(::title))
    return JSONObject().put("name", row.kid.name).put("to_do", list { !it.done }).put("waiting_for_parent", list { it.waiting })
        .put("done", list { it.done && !it.waiting }).put("stars_this_week", row.week.stars).put("stars_waiting", row.week.pending)
        .apply { if (row.week.goal > 0) put("goal", row.week.goal) }
  }

  private fun reply(message: String) = JSONObject().put("ok", false).put("message", message)

  private fun error(message: String) = JSONObject().put("error", message)

  companion object {
    const val NAME = "hearthpane.chores"
    private const val MAX_READ = 12
    private const val LOST = "Some saved chores couldn't be read on this Portal."
    private val ME = setOf("me", "i", "my", "mine", "myself")
    private val EVERYONE = setOf("", "all", "everyone", "everybody", "us", "we", "family", "household", "kids", "the kids", "children",
        "the children", "anyone")
  }
}
