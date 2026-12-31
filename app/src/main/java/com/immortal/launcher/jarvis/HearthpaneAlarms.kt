/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.AlarmConfig
import com.immortal.launcher.AlarmLedger
import com.immortal.launcher.AlarmRinging
import com.immortal.launcher.AlarmSkip
import com.immortal.launcher.AlarmSnooze
import com.immortal.launcher.MoreAlarms
import com.immortal.launcher.ReminderDue
import com.immortal.launcher.ReminderTimeText
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The Portal's alarms and the ring under way, as [HearthpaneAlarms] sees them. */
internal interface AlarmBook {
  /** The main alarm (id [MoreAlarms.MAIN_ID]) first, then the others. */
  fun all(): List<MoreAlarms.Alarm>
  /** When [alarm] rings next: the following ring when it skips one, none when Android refused it. */
  fun upcoming(alarm: MoreAlarms.Alarm, nowMs: Long, zone: TimeZone): AlarmSkip.Upcoming = AlarmSkip.plain(alarm, nowMs, zone)
  /** Saves [alarm] in its slot and re-arms it. */
  fun save(alarm: MoreAlarms.Alarm)
  /** Turns the main alarm off, or deletes another one. */
  fun remove(id: Int)
  /** Alarms that are armed, as they were armed, though their settings can't be read. Only the main one can be [remove]d. */
  fun unread(): List<MoreAlarms.Alarm> = emptyList()
  /** Slot [id] can't be read: an alarm may be in it, which saving another one there would erase. */
  fun wouldLose(id: Int): Boolean = false
  /** Turns off the alarms that are armed though their settings can't be read; returns when they would have rung. */
  fun turnOffUnreadable(): List<Long> = emptyList()
  /** The main alarm was turned off, but that couldn't be saved. */
  fun offUntilRestart(): Boolean = false
  fun ringing(): AlarmRinging.Ring?
  /** Alarms that will ring again after a snooze, soonest first; their own switch may already be off. */
  fun snoozed(): List<AlarmLedger.Snooze> = emptyList()
  fun cancelSnooze(id: Int) {}
  /** Alarms nobody answered in the last day, newest first. */
  fun missed(): List<AlarmLedger.Missed> = emptyList()
  fun snooze(minutes: Int): AlarmRinging.Ring?
  fun dismiss(): AlarmRinging.Ring?
}

/**
 * `hearthpane.alarms` for Jarvis: the Portal's alarms (Tools › Alarm is the main one, Jarvis can add up to
 * [MoreAlarms.MAX] more), one-off or repeating on chosen days, and the ring under way ("snooze", "stop"). Each rings
 * on this Portal over the lock screen and the screensaver, quiet hours or not (an alarm is asked for). A new time is
 * added beside the others; moving one needs `replace` (and `from` when several are on). Arguments are untrusted
 * (model output). Pure apart from [book], so every rule is JVM-tested.
 */
internal class HearthpaneAlarms(
    private val book: AlarmBook,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> TimeZone = TimeZone::getDefault,
    private val use24: () -> Boolean = { false },
) {
  fun invoke(argsJson: String?): JSONObject {
    val args = try { JSONObject(argsJson ?: "{}") } catch (_: JSONException) { return error("arguments must be a JSON object") }
    return runCatching {
      when (args.optString("action").trim().lowercase()) {
        "set", "add" -> set(args)
        "list", "get", "read" -> read()
        "cancel", "off", "delete", "remove" -> cancel(args)
        "snooze" -> snooze(args)
        "stop", "dismiss" -> stop()
        else -> error("action must be set, list, cancel, snooze or stop")
      }
    }.getOrElse { error("alarms unavailable") }
  }

  private fun set(args: JSONObject): JSONObject {
    val timeRaw = (args.opt("time") as? String)?.trim().orEmpty()
    if (timeRaw.isEmpty()) return error("time is required, in 24-hour form, e.g. 07:00")
    val clock = ReminderTimeText.parse(timeRaw) ?: return error("time must look like 07:00")
    val days = AlarmDays.parse(args.opt("repeat") as? String) ?: return error("repeat must be once, weekdays, weekends, " +
        "every day or weekday names such as monday and friday")
    val label = (args.opt("label") as? String)?.trim()?.take(MAX_LABEL)?.ifEmpty { null }
    val read = runCatching { book.all() }.getOrNull() ?: return cantRead()
    val all = read.filterNot { book.wouldLose(it.id) }
    val on = all.filter { it.config.enabled }
    val same = all.firstOrNull { it.config.hour == clock.hour && it.config.minute == clock.minute && it.config.days == days }
    val slot: MoreAlarms.Alarm? = when {
      same != null -> same
      (args.opt("replace") as? Boolean) == true -> when (val picked = pick(on, args.opt("from") as? String, null)) {
        is Pick.One -> picked.alarm
        is Pick.None -> return picked.reply
        is Pick.Many -> return needsWhich(on, "Which alarm should move?")
      }
      else -> null
    }
    val target = slot ?: freeSlot(all) ?: return if ((MoreAlarms.MAIN_ID..MoreAlarms.MAX).any(book::wouldLose)) cantRead()
    else JSONObject().put("ok", false).put("message",
        "The Portal keeps up to ${MoreAlarms.MAX + 1} alarms and they're all in use. Ask the user which one to turn off.")
    val wanted = MoreAlarms.Alarm(target.id, AlarmConfig.Config(true, clock.hour, clock.minute,
        label ?: target.config.label.takeIf { slot != null || target.id == MoreAlarms.MAIN_ID }?.ifEmpty { null } ?: DEFAULT_LABEL,
        days))
    book.save(wanted)
    val next = nextText(wanted) ?: return JSONObject().put("ok", false).put("message", refusal(wanted) +
        " It can be turned off and on again in Tools › Alarm to try once more.")
    val count = book.all().count { it.config.enabled && nextText(it) != null }
    return JSONObject().put("ok", true).put("message", "Alarm set ${describe(wanted.config)}. Next one: $next." +
        if (count > 1) " You have $count alarms on." else "")
  }

  /**
   * The main slot when it's off, else the lowest free other slot (as an off alarm); null when all are taken. A slot whose
   * alarm is ringing or snoozed is taken though its switch is off: turning the new alarm off would end that snooze. So
   * is one that can't be read; [all] leaves those out.
   */
  private fun freeSlot(all: List<MoreAlarms.Alarm>): MoreAlarms.Alarm? {
    val waiting = book.snoozed().map { it.id }.toSet() + listOfNotNull(book.ringing()?.id)
    all.firstOrNull { it.id == MoreAlarms.MAIN_ID && !it.config.enabled && it.id !in waiting }?.let { return it }
    val others = all.filter { it.id != MoreAlarms.MAIN_ID }
    val free = others.firstOrNull { !it.config.enabled && it.id !in waiting }?.id ?:
        (1..MoreAlarms.MAX).firstOrNull { id -> id !in waiting && others.none { it.id == id } && !book.wouldLose(id) }
        ?: return null
    return MoreAlarms.Alarm(free, AlarmConfig.Config(false, 0, 0, DEFAULT_LABEL, emptySet()))
  }

  /** The alarms that are on and can be read. When there are [unread] ones, settings that can't be opened don't matter. */
  private fun readable(unread: List<MoreAlarms.Alarm>): List<MoreAlarms.Alarm> =
      (if (unread.isEmpty()) book.all() else runCatching { book.all() }.getOrDefault(emptyList()))
          .filter { a -> a.config.enabled && unread.none { it.id == a.id } }

  private fun soonest(): MoreAlarms.Alarm? = book.unread().let { sorted(readable(it) + it) }.firstOrNull()

  private fun cantRead() = JSONObject().put("ok", false).put("message", "The alarm was not set. The Portal can't read all " +
      "its saved alarms right now, and adding one could erase them. Nothing was changed. Restarting the Portal may help.")

  private fun read(): JSONObject {
    val unread = book.unread()
    val saved = sorted(readable(unread))
    // One that Android refused is on but won't ring: it has its own sentence and isn't counted.
    val (on, wontRing) = saved.partition { nextText(it) != null }
    val refused = wontRing.map(::refusal)
    val unsure = unread.map { "The alarm ${describe(it.config)} can't be read right now, but it may still ring." }
    val extra = (refused + unsure + listOfNotNull(
        book.snoozed().firstOrNull()?.let { "An alarm is snoozed until ${ReminderDue.clock(it.atMs, zone(), use24())}." },
        book.missed().ifEmpty { null }?.let { all ->
          val times = HearthpaneLists.spoken(all.map { ReminderDue.clock(it.atMs, zone(), use24()) })
          if (all.size == 1) "The alarm at $times was missed." else "The alarms at $times were missed."
        }))
        .joinToString("") { " $it" }
    if (saved.isEmpty()) return JSONObject().put("ok", true).put("set", book.snoozed().isNotEmpty() || unread.isNotEmpty())
        .put("message", if (extra.isEmpty()) "No alarm is on." else extra.trim())
    val next = on.firstOrNull()?.let { nextText(it) }?.let { " Next one: $it." }.orEmpty()
    val message = if (on.isEmpty()) "" else if (on.size == 1) "The alarm is on ${describe(on.single().config)}.$next"
    else "You have ${on.size} alarms on: ${HearthpaneLists.spoken(on.map { short(it.config) })}.$next"
    return JSONObject().put("ok", true).put("set", true).put("message", (message + extra).trim()).put("alarms", json(saved))
  }

  private fun cancel(args: JSONObject): JSONObject {
    val time = (args.opt("time") as? String)?.trim()?.ifEmpty { null } ?: (args.opt("from") as? String)?.trim()?.ifEmpty { null }
    val label = (args.opt("label") as? String)?.trim()?.ifEmpty { null }
    val all = (args.opt("all") as? Boolean) == true
    if (time == null && label == null && !all) {
      if (book.ringing() != null) return stop()
      // "Turn off the alarm" just after a snooze means the one about to ring again, not next week's.
      if (book.snoozed().isNotEmpty()) return endSnoozes(book.snoozed())
    }
    // The sound first, whatever the disk says to the rest.
    val stopped = all && book.ringing() != null && book.dismiss() != null
    val snoozedHits = if (all) book.snoozed() else book.snoozed().filter { s -> matches(s, time, label) }
    val unread = book.unread()
    // The main alarm can be turned off without being read; "all" turns off every unread one below.
    val on = readable(unread) + unread.filter { !all && it.id == MoreAlarms.MAIN_ID }
    val unreadable = if (all) book.turnOffUnreadable() else emptyList()
    if (on.isEmpty() && unreadable.isEmpty()) return if (snoozedHits.isNotEmpty()) endSnoozes(snoozedHits)
        else if (stopped) stoppedReply()
        else if (unread.isNotEmpty()) JSONObject().put("ok", false).put("message", "That alarm can't be read right now, so it " +
            "can't be turned off on its own, and it may still ring. Turning off all alarms works.")
        else JSONObject().put("ok", true).put("message", "There's no alarm on.")
    // Saved as off first: when the disk refuses, the alarm is still on and what is armed still rings.
    if (all) {
      on.forEach { book.remove(it.id) }
      snoozedHits.forEach { book.cancelSnooze(it.id) }
      val count = on.size + unreadable.size
      return JSONObject().put("ok", true).put("message", when {
        count > 1 -> "Turned off all $count alarms."
        on.isEmpty() -> "Turned off the alarm for ${ReminderDue.clock(unreadable.single(), zone(), use24())}."
        else -> "Turned off the alarm ${describe(on.single().config)}."
      } + mayReturn())
    }
    val gone = when (val picked = pick(on, time, label)) {
      is Pick.One -> listOf(picked.alarm)
      is Pick.Many -> if (time == null && label == null) return needsWhich(on, "Which alarm should go off?") else picked.alarms
      is Pick.None -> return if (snoozedHits.isNotEmpty()) endSnoozes(snoozedHits) else picked.reply
    }
    gone.forEach { book.remove(it.id) }
    snoozedHits.forEach { book.cancelSnooze(it.id) }
    return JSONObject().put("ok", true).put("message",
        (if (gone.size == 1) "Turned off the alarm ${describe(gone.single().config)}."
        else "Turned off ${gone.size} alarms: ${HearthpaneLists.spoken(gone.map { short(it.config) })}.") +
        if (gone.any { it.id == MoreAlarms.MAIN_ID }) mayReturn() else "")
  }

  private fun mayReturn(): String = if (!book.offUntilRestart()) "" else
      " That couldn't be saved, so an alarm may be back after the Portal restarts."

  private fun snooze(args: JSONObject): JSONObject {
    val minutes = if (args.has("minutes")) args.optInt("minutes", -1) else AlarmSnooze.MINUTES
    if (minutes !in AlarmSnooze.ALLOWED_MINUTES) return error("minutes must be 1 to 30")
    book.snooze(minutes) ?: return notRinging()
    return JSONObject().put("ok", true).put("message", "Snoozed for $minutes minute${if (minutes == 1) "" else "s"}.")
  }

  /** By the name, by the time it will ring again, or by the alarm's own time. */
  private fun matches(s: AlarmLedger.Snooze, time: String?, label: String?): Boolean {
    if (time == null && label == null) return false
    val clock = time?.let { ReminderTimeText.parse(it) ?: return false }
    val again = Calendar.getInstance(zone()).apply { timeInMillis = s.atMs }
    val own = book.all().firstOrNull { it.id == s.id }?.config
    val timeFits = clock == null || (again.get(Calendar.HOUR_OF_DAY) == clock.hour && again.get(Calendar.MINUTE) == clock.minute) ||
        (own?.hour == clock.hour && own.minute == clock.minute)
    val words = label?.lowercase()
    return timeFits && (words == null || s.label.lowercase().contains(words) || words.contains(s.label.lowercase()))
  }

  private fun endSnoozes(snoozes: List<AlarmLedger.Snooze>): JSONObject {
    snoozes.forEach { book.cancelSnooze(it.id) }
    return snoozeOff(snoozes)
  }

  private fun snoozeOff(ended: List<AlarmLedger.Snooze>): JSONObject {
    val times = HearthpaneLists.spoken(ended.map { ReminderDue.clock(it.atMs, zone(), use24()) })
    val on = soonest()?.let { nextText(it) }
    return JSONObject().put("ok", true).put("message", "Turned off the alarm snoozed until $times." +
        if (on == null) "" else " The next alarm is $on.")
  }

  private fun stop(): JSONObject {
    book.dismiss() ?: return if (book.snoozed().isEmpty()) notRinging() else endSnoozes(book.snoozed())
    return stoppedReply()
  }

  private fun stoppedReply() = JSONObject().put("ok", true).put("message", "Stopped the alarm.")

  private fun notRinging() = JSONObject().put("ok", false).put("message", "No alarm is ringing right now.")

  private sealed interface Pick {
    data class One(val alarm: MoreAlarms.Alarm) : Pick
    data class Many(val alarms: List<MoreAlarms.Alarm>) : Pick
    data class None(val reply: JSONObject) : Pick
  }

  /** The alarms among [on] at [time] and/or named [label]; all of them when neither is given. */
  private fun pick(on: List<MoreAlarms.Alarm>, time: String?, label: String?): Pick {
    if (on.isEmpty()) return Pick.None(JSONObject().put("ok", false).put("message", "There's no alarm on."))
    val clock = time?.let { ReminderTimeText.parse(it) ?: return Pick.None(error("time must look like 07:00")) }
    val words = label?.lowercase()
    val hits = on.filter { a ->
      (clock == null || (a.config.hour == clock.hour && a.config.minute == clock.minute)) &&
          (words == null || a.config.label.lowercase().contains(words) || words.contains(a.config.label.lowercase()))
    }
    return when (hits.size) {
      0 -> Pick.None(JSONObject().put("ok", false).put("message", "There's no alarm like that. The alarms on are " +
          "${HearthpaneLists.spoken(sorted(on).map { short(it.config) })}."))
      1 -> Pick.One(hits.single())
      else -> Pick.Many(hits)
    }
  }

  private fun needsWhich(on: List<MoreAlarms.Alarm>, question: String) = JSONObject().put("ok", false)
      .put("needs_which", true).put("alarms", json(sorted(on)))
      .put("message", "$question The alarms on are ${HearthpaneLists.spoken(sorted(on).map { short(it.config) })}. " +
          "Ask the user, then call again with from (the old time) or label.")

  private fun sorted(alarms: List<MoreAlarms.Alarm>): List<MoreAlarms.Alarm> =
      alarms.map { it to (book.upcoming(it, now(), zone()).nextMs ?: Long.MAX_VALUE) }.sortedBy { it.second }.map { it.first }

  private fun json(alarms: List<MoreAlarms.Alarm>) = JSONArray().apply {
    alarms.forEach { a ->
      put(JSONObject().put("time", "%02d:%02d".format(a.config.hour, a.config.minute))
          .put("repeat", AlarmDays.spoken(a.config.days).ifEmpty { "once" }).put("label", a.config.label))
    }
  }

  /** When the next alarm rings ("tomorrow at 7 am"), null when none will; for the Good night routine. */
  fun nextSpoken(): String? = runCatching {
    soonest()?.let { nextText(it) }
  }.getOrNull()

  /** An alarm that is on always has a next ring, unless Android refused it. */
  private fun refusal(alarm: MoreAlarms.Alarm) = "Android refused the alarm ${describe(alarm.config)}, so it won't ring."

  /** "for 7 am on weekdays", "for 6:30 am" (one-off). */
  private fun describe(c: AlarmConfig.Config): String {
    val days = AlarmDays.spoken(c.days)
    return "for ${clockText(c.hour, c.minute)}" + if (days.isEmpty()) "" else " $days"
  }

  /** "6:30 am on weekdays (Gym)": the label only when it isn't the default. */
  private fun short(c: AlarmConfig.Config): String {
    val days = AlarmDays.spoken(c.days)
    return clockText(c.hour, c.minute) + (if (days.isEmpty()) "" else " $days") +
        if (c.label.isBlank() || c.label == DEFAULT_LABEL) "" else " (${c.label})"
  }

  private fun clockText(hour: Int, minute: Int): String {
    val cal = Calendar.getInstance(zone()).apply {
      timeInMillis = now(); set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0)
    }
    return ReminderDue.clock(cal.timeInMillis, zone(), use24())
  }

  /** "today at 6 pm", "tomorrow at 7 am", "Friday at 7 am", or "Friday 15 January at 7 am" past a skipped Friday. */
  private fun nextText(alarm: MoreAlarms.Alarm): String? {
    val from = Calendar.getInstance(zone()).apply { timeInMillis = now() }
    val upcoming = book.upcoming(alarm, from.timeInMillis, zone())
    val at = upcoming.nextMs ?: return null
    val atCal = Calendar.getInstance(zone()).apply { timeInMillis = at }
    val clock = ReminderDue.clock(at, zone(), use24())
    return when (daysBetween(from, atCal)) {
      0 -> "today at $clock"
      1 -> "tomorrow at $clock"
      else -> AlarmDays.name(atCal.get(Calendar.DAY_OF_WEEK)) +
          (if (upcoming.needsDate(from.timeInMillis, zone())) dateText(atCal) else "") + " at $clock"
    }
  }

  private fun dateText(day: Calendar) =
      " ${day.get(Calendar.DAY_OF_MONTH)} ${day.getDisplayName(Calendar.MONTH, Calendar.LONG, Locale.US)}"

  private fun daysBetween(a: Calendar, b: Calendar): Int {
    fun midnight(c: Calendar) = (c.clone() as Calendar).apply {
      set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return Math.round((midnight(b) - midnight(a)) / DAY_MS).toInt()
  }

  private fun error(message: String) = JSONObject().put("error", message)

  companion object {
    const val NAME = "hearthpane.alarms"
    private const val MAX_LABEL = 30
    private const val DEFAULT_LABEL = "Alarm"
    private const val DAY_MS = 86_400_000.0
  }
}
