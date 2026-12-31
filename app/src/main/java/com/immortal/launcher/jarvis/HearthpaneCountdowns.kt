/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.CountdownCard
import com.immortal.launcher.CountdownConfig
import com.immortal.launcher.WhosThereContent
import java.util.Calendar
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * `hearthpane.countdowns` for Jarvis: "how many days until the trip?" → one saved countdown by name, or the next
 * [MAX_NEXT] as the Countdown card lists them, with the card's own count of days. Read only.
 *
 * Privacy: results go to Jarvis's model. A private countdown gives only its day, as on the card, and asking for it by
 * name sounds exactly like asking for one that doesn't exist. Arguments are untrusted (model output); no answer
 * repeats them. Pure apart from its seams.
 */
internal class HearthpaneCountdowns(
    /** Null when the saved countdowns can't be read: that is not "none". */
    private val saved: () -> CountdownConfig.Saved?,
    /** Guest mode hides the Countdown card. */
    private val hidden: () -> Boolean,
    private val now: () -> Calendar = Calendar::getInstance,
) {
  fun invoke(argsJson: String?): JSONObject {
    val args = try { JSONObject(argsJson ?: "{}") } catch (_: JSONException) { return error("arguments must be a JSON object") }
    return runCatching { answer((args.opt("name") as? String).orEmpty()) }.getOrElse { error("countdowns unavailable") }
  }

  private fun answer(name: String): JSONObject {
    if (hidden()) return reply("The countdowns are hidden while guests are here.")
    val all = saved() ?: return reply("I couldn't read the saved countdowns.")
    val today = now()
    val events = CountdownConfig.sorted(all.dated, today)
    val unreadable = when (all.unreadable) {
      0 -> ""
      1 -> " One saved countdown can't be read."
      else -> " ${all.unreadable} saved countdowns can't be read."
    }
    if (events.isEmpty()) return if (all.unreadable > 0) reply("I can't say:$unreadable")
        else JSONObject().put("ok", true).put("countdowns", JSONArray()).put("message", "No countdowns are saved on this Portal.")
    return if (words(name).isEmpty()) next(events, today, unreadable) else named(events, name, today, unreadable)
  }

  private fun next(events: List<CountdownConfig.Event>, today: Calendar, unreadable: String): JSONObject {
    val ahead = events.filter { it.daysUntil(today) >= 0 }
    val shown = ahead.take(MAX_NEXT)
    val more = if (ahead.size > shown.size) " ${ahead.size - shown.size} more after that." else ""
    val message = when (shown.size) {
      0 -> "No saved countdown is still ahead."
      1 -> sentence(shown.single(), today)
      else -> "The next countdowns: ${HearthpaneLists.spoken(shown.map { "${title(it)} ${it.phrase(today)}" })}."
    }
    return ok(shown, today, message + more + unreadable)
  }

  private fun named(events: List<CountdownConfig.Event>, name: String, today: Calendar, unreadable: String): JSONObject {
    val (priv, public) = events.partition { WhosThereContent.isPrivate(it.label) }
    val found = called(public, name)
    // Of two with that name, "until" means the one still to come.
    val meant = found.singleOrNull() ?: found.filter { it.daysUntil(today) >= 0 }.singleOrNull()
    if (meant != null) return ok(listOf(meant), today, sentence(meant, today))
    if (found.isNotEmpty()) {
      val shown = found.take(MAX_NAMED)
      return JSONObject().put("ok", false).put("needs_which", true).put("countdowns", json(shown, today)).put("message",
          "Which one? ${HearthpaneLists.spoken(shown.map { "${title(it)} ${it.phrase(today)}" })}. Ask the user.")
    }
    val others = public.take(MAX_NAMED).map(::title)
    return reply("There's no saved countdown by that name." +
        (if (others.isEmpty()) "" else " Saved: ${HearthpaneLists.spoken(others)}.") +
        (if (priv.isEmpty()) "" else " Private ones are not read out by name.") + unreadable)
  }

  /** Those called [name]: with just its words, else with all of them and more, else with some of them and no others. */
  private fun called(events: List<CountdownConfig.Event>, name: String): List<CountdownConfig.Event> {
    val want = words(name)
    val named = events.map { it to words(it.label) }.filter { it.second.isNotEmpty() }
    return named.filter { it.second == want }
        .ifEmpty { named.filter { it.second.containsAll(want) } }
        .ifEmpty { named.filter { want.containsAll(it.second) } }
        .map { it.first }
  }

  private fun words(text: String): Set<String> = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+"))
      .filter { it.isNotEmpty() && it !in STOP }
      .map { if (it.length > 3 && it.endsWith("s") && !it.endsWith("ss")) it.dropLast(1) else it }.toSet()

  private fun sentence(e: CountdownConfig.Event, today: Calendar): String =
      "${title(e)} ${if (e.daysUntil(today) < 0) "was" else "is"} ${e.phrase(today)}."

  /** The card's name without its picture, which can't be said. */
  private fun title(e: CountdownConfig.Event): String =
      if (WhosThereContent.isPrivate(e.label)) "A private one" else CountdownCard.name(e.copy(emoji = "")).take(MAX_TITLE)

  private fun json(events: List<CountdownConfig.Event>, today: Calendar) = JSONArray(events.map {
    JSONObject().put("name", title(it)).put("days", it.daysUntil(today)).put("when", it.phrase(today))
  })

  private fun ok(events: List<CountdownConfig.Event>, today: Calendar, message: String) =
      JSONObject().put("ok", true).put("countdowns", json(events, today)).put("message", message)

  private fun reply(message: String) = JSONObject().put("ok", false).put("message", message)

  private fun error(message: String) = JSONObject().put("error", message)

  companion object {
    const val NAME = "hearthpane.countdowns"
    const val MAX_NEXT = 3
    private const val MAX_NAMED = 5
    private const val MAX_TITLE = 80
    private val STOP = setOf("the", "a", "an", "of", "to", "my", "our", "until", "till", "s", "countdown", "countdowns")
  }
}
