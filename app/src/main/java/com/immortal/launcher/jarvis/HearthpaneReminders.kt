/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.Reminder
import com.immortal.launcher.ReminderDraft
import com.immortal.launcher.ReminderDue
import com.immortal.launcher.ReminderResult
import com.immortal.launcher.ReminderState
import com.immortal.launcher.ReminderTimeText
import com.immortal.launcher.ReminderVisibility
import com.immortal.launcher.WhosTherePerson
import com.immortal.launcher.WhosThereUi
import com.immortal.launcher.WhosThereView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * `hearthpane.reminders` for Jarvis: add, list, complete. Arguments are untrusted (model output).
 *
 * Privacy: tool results go to Jarvis's model, so a private reminder's title or id is NEVER in a
 * result — lists give a count, and completing one by its words (allowed only for its owner, alone
 * on their Home) answers without echoing it. When several fit equally well nothing changes and it
 * asks (`needs_which`). "me" is the person whose own Home is showing now; nobody recognised → "Who's this for?". Pure apart from its seams, so every rule is JVM-tested.
 */
internal class HearthpaneReminders(
    private val who: () -> WhosThereUi,
    private val state: () -> ReminderState,
    private val add: (ReminderDraft) -> ReminderResult,
    private val setDone: (id: String) -> ReminderResult,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> TimeZone = TimeZone::getDefault,
    private val use24: () -> Boolean = { false },
) {
  fun invoke(argsJson: String?): JSONObject {
    val args = try { JSONObject(argsJson ?: "{}") } catch (_: JSONException) { return error("arguments must be a JSON object") }
    return runCatching {
      when (args.optString("action").trim().lowercase()) {
        "add" -> add(args)
        "list" -> list(args)
        "complete", "done" -> complete(args)
        else -> error("action must be add, list or complete")
      }
    }.getOrElse { error("reminders unavailable") }
  }

  private sealed interface Owner {
    data object Household : Owner
    data class Person(val p: WhosTherePerson) : Owner
    data class Ask(val reply: JSONObject) : Owner
  }

  private fun resolve(raw: String?, ui: WhosThereUi, defaultMe: Boolean): Owner {
    val text = raw?.trim()?.lowercase().orEmpty()
    val people = ui.people
    return when {
      text.isEmpty() && !defaultMe -> Owner.Household
      text in HOUSEHOLD_WORDS -> Owner.Household
      text.isEmpty() || text in ME_WORDS -> me(ui)?.let { Owner.Person(it) } ?: if (people.isEmpty()) Owner.Household else Owner.Ask(
          JSONObject().put("needs_person", true).put("message", "Who's this for? Ask the user: one of " +
              (people.map { it.name } + "the household").joinToString(", ") + ".").put("people", JSONArray(people.map { it.name })))
      else -> people.firstOrNull { it.name.equals(raw!!.trim(), ignoreCase = true) }?.let { Owner.Person(it) }
          ?: Owner.Ask(JSONObject().put("needs_person", true).put("message", "No one called ${raw!!.trim().take(MAX_NAME)} is set up " +
              "in Who's there?. Ask who it's for: " + (people.map { it.name } + "the household").joinToString(", ") + "."))
    }
  }

  /** The adult or teen (or kid) whose own Home is up and confirmed; null when nobody is. */
  private fun me(ui: WhosThereUi): WhosTherePerson? {
    val view = ui.view as? WhosThereView.Personal ?: return null
    return if (view.confirm) null else ui.owner
  }

  private fun add(args: JSONObject): JSONObject {
    val title = args.optString("title").trim().take(MAX_TITLE)
    if (title.isEmpty()) return error("title is required: what to remember")
    val ui = who()
    val owner = when (val o = resolve(args.opt("for") as? String, ui, defaultMe = false)) {
      is Owner.Ask -> return o.reply
      Owner.Household -> null
      is Owner.Person -> o.p
    }
    val due = when (val d = due(args)) {
      is Due.Bad -> return error(d.message)
      is Due.At -> d.ms
      Due.None -> null
    }
    val wantsPrivate = (args.opt("private") as? Boolean) ?: ReminderVisibility.defaultPrivate(owner)
    val private = wantsPrivate && ReminderVisibility.canBePrivate(owner)
    val draft = ReminderDraft(title, owner?.id, owner?.name.orEmpty(), due, private)
    return when (val r = add(draft)) {
      is ReminderResult.Refused -> error(if (r.code == "too_many_reminders") "too many reminders; finish some first" else "couldn't add it")
      is ReminderResult.Ok -> {
        val whom = owner?.let { "for ${it.name}" } ?: "for the household"
        val whenText = due?.let { " " + spokenWhen(it) }.orEmpty()
        val privacy = if (private) " It's private: it shows only on ${owner!!.name}'s Home while they're alone." else ""
        JSONObject().put("ok", true).put("message", "Added $whom$whenText: $title.$privacy")
      }
    }
  }

  private fun list(args: JSONObject): JSONObject {
    val ui = who()
    val s = state()
    val owner = when (val o = resolve(args.opt("for") as? String, ui, defaultMe = me(ui) != null)) {
      is Owner.Ask -> return o.reply
      Owner.Household -> null
      is Owner.Person -> o.p
    }
    val open = s.live.filter { it.open }
    val scoped = if (owner == null) open.filter { it.household }
        else open.filter { ReminderVisibility.belongsTo(it, owner, ui.people) }
    val (priv, public) = scoped.partition { it.private }
    val items = JSONArray(public.sortedWith(ReminderVisibility.order).take(MAX_LIST).map(::itemJson))
    val out = JSONObject().put("ok", true).put("for", owner?.name ?: "household").put("count", public.size).put("reminders", items)
    val more = public.size - items.length()
    if (more > 0) out.put("more", more).put("more_note", "Say after these: and $more more.")
    if (priv.isNotEmpty()) out.put("private_count", priv.size).put("private_note",
        "${priv.size} private reminder${if (priv.size == 1) "" else "s"} not read out; they're on ${owner?.name ?: "their"}'s Home.")
    return out
  }

  private fun complete(args: JSONObject): JSONObject {
    val ui = who()
    val s = state()
    val id = (args.opt("id") as? String)?.trim()
    val words = args.optString("title").trim().take(MAX_TITLE)
    val owner = me(ui)
    // The owner alone on their own Home may tick off their private ones by saying them.
    val privateOk = owner != null && !ui.hidePrivate
    val candidates = s.live.filter { r -> r.open && (!r.private || (privateOk && ReminderVisibility.belongsTo(r, owner!!, ui.people))) }
    val found = when {
      !id.isNullOrEmpty() -> candidates.filter { it.id == id && !it.private }
      words.isNotEmpty() -> matches(candidates, words, owner, ui)
      else -> return error("say which reminder: give its title or id")
    }
    if (found.size > 1) return askWhich(found, ui.people)
    val target = found.firstOrNull() ?: return JSONObject().put("ok", false).put("message", "I couldn't find that reminder.")
    return when (setDone(target.id)) {
      is ReminderResult.Ok -> JSONObject().put("ok", true).put("message",
          if (target.private) "Done. Marked your private reminder complete." else "Done: ${target.title}.")
      is ReminderResult.Refused -> error("couldn't complete it")
    }
  }

  /**
   * What was meant: the exact title, else the closest one. Among equals the person's own wins if it is the only one of
   * theirs; otherwise all of them, their own first, to ask about.
   */
  private fun matches(candidates: List<Reminder>, said: String, owner: WhosTherePerson?, ui: WhosThereUi): List<Reminder> {
    val title = plain(said)
    val want = words(said)
    val equal = candidates.filter { title.isNotEmpty() && plain(it.title) == title }
        .ifEmpty { closest(candidates, want) }.ifEmpty { privateOnes(candidates, want) }
    val (own, others) = equal.partition { owner != null && ReminderVisibility.belongsTo(it, owner, ui.people) }
    return if (own.size == 1) own else own.sortedWith(ReminderVisibility.order) + others.sortedWith(ReminderVisibility.order)
  }

  private class Match(val reminder: Reminder, val overlap: Double, val shared: Int)

  /** Those whose words best cover [want]; of two covered equally well, the one that shares more words. */
  private fun closest(candidates: List<Reminder>, want: Set<String>): List<Reminder> {
    if (want.isEmpty()) return emptyList()
    val close = candidates.map { r ->
      val have = words(r.title)
      val shared = want.count { it in have }
      Match(r, shared.toDouble() / maxOf(1, minOf(want.size, have.size)), shared)
    }.filter { it.overlap >= MATCH }
    val best = close.maxWithOrNull(compareBy<Match> { it.overlap }.thenBy { it.shared }) ?: return emptyList()
    return close.filter { it.overlap == best.overlap && it.shared == best.shared }.map { it.reminder }
  }

  /** "The private one", the answer to [askWhich]'s "a private one". */
  private fun privateOnes(candidates: List<Reminder>, want: Set<String>): List<Reminder> {
    if (PRIVATE !in want) return emptyList()
    val hidden = candidates.filter { it.private }
    val rest = want - PRIVATE
    return if (rest.isEmpty()) hidden else closest(hidden, rest)
  }

  /** Changes nothing. A private one is only counted: neither its title nor its id is in the reply. */
  private fun askWhich(equal: List<Reminder>, people: List<WhosTherePerson>): JSONObject {
    val (hidden, public) = equal.partition { it.private }
    val named = public.take(MAX_NAMED)
    val options = named.map { label(it, public, people) } + listOfNotNull(
        when (hidden.size) { 0 -> null; 1 -> "a private one"; else -> "${hidden.size} private ones" },
        (public.size - named.size).takeIf { it > 0 }?.let { "$it more" })
    return JSONObject().put("ok", false).put("needs_which", true).put("reminders", JSONArray(named.map(::itemJson)))
        .put("message", "Which reminder? There are ${HearthpaneLists.spoken(options)}. Ask the user, then call again with its id, " +
            "or with the words the user says.")
  }

  /** The title; with its time when another has the same title, and with whom it is for when that is the same too. */
  private fun label(r: Reminder, among: List<Reminder>, people: List<WhosTherePerson>): String {
    val twins = among.filter { it.id != r.id && plain(it.title) == plain(r.title) }
    if (twins.isEmpty()) return r.title
    val time = r.dueMs?.let(::spokenWhen) ?: "with no time"
    if (twins.none { it.dueMs == r.dueMs }) return "${r.title} ($time)"
    val whom = if (r.household) "the household" else ReminderVisibility.ownerLabel(r, people)
    return "${r.title} ($time, for $whom)"
  }

  private fun plain(text: String): String = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.joinToString(" ")

  private fun words(text: String): Set<String> =
      text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in STOP }.toSet()

  private sealed interface Due {
    data object None : Due
    data class At(val ms: Long) : Due
    data class Bad(val message: String) : Due
  }

  /** `time` "18:00" / "6 pm", optional `date` "YYYY-MM-DD"; a time alone is its next occurrence. */
  private fun due(args: JSONObject): Due {
    val timeRaw = (args.opt("time") as? String)?.trim().orEmpty()
    val dateRaw = (args.opt("date") as? String)?.trim().orEmpty()
    val dayRaw = (args.opt("day") as? String)?.trim()?.lowercase().orEmpty()
    if (timeRaw.isEmpty() && dateRaw.isEmpty() && dayRaw.isEmpty()) return Due.None
    val clock = if (timeRaw.isEmpty()) null else ReminderTimeText.parse(timeRaw) ?: return Due.Bad("time must look like 18:00")
    val nowMs = now()
    // The model's own "today" can be a UTC date; relative days are resolved here, on the Portal's clock.
    if (dayRaw.isNotEmpty()) {
      val offset = dayOffset(dayRaw, nowMs) ?: return Due.Bad("day must be today, tomorrow or a weekday")
      return ReminderDue.dueFrom(offset, clock, nowMs, zone())?.let { Due.At(it) } ?: Due.Bad("that time has already passed")
    }
    if (dateRaw.isEmpty()) return Due.At(ReminderDue.nextAt(clock!!.hour, clock.minute, nowMs, zone()))
    val m = DATE.matchEntire(dateRaw) ?: return Due.Bad("date must look like 2026-11-20")
    val ms = ReminderDue.at(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
        clock?.hour ?: DEFAULT_HOUR, clock?.minute ?: 0, zone()) ?: return Due.Bad("that date doesn't exist")
    return if (ms <= nowMs) Due.Bad("that time has already passed") else Due.At(ms)
  }

  /** today 0, tomorrow 1, a weekday its next occurrence (1..7 days ahead); null for anything else. */
  private fun dayOffset(day: String, nowMs: Long): Int? = when (day) {
    "today", "tonight" -> 0
    "tomorrow" -> 1
    else -> WEEKDAYS.indexOf(day).takeIf { it >= 0 }?.let { target ->
      val today = java.util.Calendar.getInstance(zone()).apply { timeInMillis = nowMs }.get(java.util.Calendar.DAY_OF_WEEK) - 1
      ((target - today + 7) % 7).let { if (it == 0) 7 else it }
    }
  }

  /**
   * "at 6 pm today", "tomorrow at 9 am", "on Saturday at 10 am" up to six days ahead, then "on 16 January at 10 am".
   * Overdue as soon as it has passed, as on the cards ([ReminderDue.isOverdue]). In English, as the sentences around it are.
   */
  private fun spokenWhen(ms: Long): String {
    val tz = zone()
    val clock = ReminderDue.clock(ms, tz, use24())
    val nowMs = now()
    val days = ReminderDue.dayOf(ms, tz) - ReminderDue.dayOf(nowMs, tz)
    fun written(pattern: String) = SimpleDateFormat(pattern, Locale.ENGLISH).apply { timeZone = tz }.format(Date(ms))
    // The year only where the day alone could be taken for another one.
    fun date() = written(if (abs(days) < NEARLY_A_YEAR) "d MMMM" else "d MMMM yyyy")
    return when {
      days == 0L -> if (ms < nowMs) "overdue since $clock today" else "at $clock today"
      days == 1L -> "tomorrow at $clock"
      days in 2L..6L -> "on ${written("EEEE")} at $clock"
      days > 6L -> "on ${date()} at $clock"
      days == -1L -> "overdue since yesterday $clock"
      else -> "overdue since ${date()} at $clock"
    }
  }

  private fun itemJson(r: Reminder): JSONObject = JSONObject().put("id", r.id).put("title", r.title).also { o ->
    r.dueMs?.let { o.put("due", spokenWhen(it)) }
  }

  private fun error(message: String) = JSONObject().put("error", message)

  companion object {
    const val NAME = "hearthpane.reminders"
    private const val MAX_TITLE = 120
    private const val MAX_NAME = 40
    private const val MAX_LIST = 10
    /** Titles named when it asks which one. */
    private const val MAX_NAMED = 3
    private const val MATCH = 0.6
    private const val PRIVATE = "private"
    private const val DEFAULT_HOUR = 9
    private const val NEARLY_A_YEAR = 330L
    private val WEEKDAYS = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private val DATE = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")
    private val ME_WORDS = setOf("me", "myself", "i", "mine", "my")
    private val HOUSEHOLD_WORDS = setOf("household", "home", "everyone", "everybody", "family", "us", "all", "the household")
    private val STOP = setOf("the", "to", "my", "a", "an", "and", "of", "for", "at", "on", "in", "up", "remind", "reminder", "me",
        // Around the title in an answer or in "I'm done with …".
        "yes", "yeah", "ok", "okay", "please", "one", "it", "that", "with", "done", "finished")
  }
}
