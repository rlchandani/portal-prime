/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import java.util.Locale
import java.util.TimeZone

/**
 * What [ReminderEditSheet] holds while it is open, and what it hands over to be saved. No screen and no store in here.
 * The day and time it opened with are kept beside the current ones: while a person has changed neither, the saved due
 * time is handed back exactly, also when it has passed or lies beyond the day choices. The same goes for the owner, who
 * may be enrolled on another Portal only.
 */
internal data class ReminderSheetForm(
    val title: String,
    /** The owner's id, enrolled here or not; null for the household. */
    val ownerId: String?,
    val private: Boolean,
    /** The local day ([ReminderDue.dayOf]) the day choices are for, so "Tomorrow" stays one date after midnight. */
    val openedDay: Long,
    val savedDue: Long?,
    val openedOffset: Int?,
    val openedTime: String,
    /** The chosen day, counted from [openedDay]; null for "No time". */
    val dayOffset: Int? = openedOffset,
    val time: String = openedTime,
    /** [ReminderAnyDayConfig]: any day can be picked, not only the next few. */
    val anyDay: Boolean = false,
) {
  sealed interface Save {
    data class Ready(val draft: ReminderDraft) : Save
    data class Problem(val message: String) : Save
  }

  /** The day choices; a saved day that is none of them is offered as its date, and so is one picked from the month. */
  fun dayOptions(locale: Locale = Locale.getDefault()): List<Pair<String, Int?>> =
      if (!anyDay) ReminderDue.dayOptions(openedDay, locale, openedOffset)
      else ReminderDue.dayOptions(openedDay, locale).let { usual ->
        usual + listOfNotNull(openedOffset, dayOffset).distinct().filter { n -> usual.none { it.second == n } }
            .map { ReminderDue.dayLabel(openedDay + it, openedDay, locale) to it }
      }

  /** What the sheet lists under "When". [ANOTHER_DAY] is no day itself: it opens the month. */
  fun dayChoices(locale: Locale = Locale.getDefault()): List<String> =
      dayOptions(locale).map { it.first } + if (anyDay) listOf(ANOTHER_DAY) else emptyList()

  /** The chosen day as [ReminderDue.dayOf] counts. */
  val chosenDay: Long? get() = dayOffset?.let { openedDay + it }

  /**
   * [day] picked from the month on [today]. Everything else stays, the time too. The choices are named from [today] on:
   * after midnight "Tomorrow" would otherwise be the day the month just called today.
   */
  fun withPicked(day: Long, today: Long): ReminderSheetForm {
    if (!ReminderMonth.mayPick(day, today)) return this
    return copy(openedDay = today, openedOffset = openedOffset?.let { (openedDay + it - today).toInt() },
        dayOffset = (day - today).toInt())
  }

  /** Choosing [next] brings up the time, or a new day for it: the field must come into sight, also on a low screen. */
  fun asksForTime(next: ReminderSheetForm): Boolean =
      next.anyDay && next.dayOffset != null && next.chosenDay != chosenDay

  fun dayLabel(locale: Locale = Locale.getDefault()): String = dayOptions(locale).first { it.second == dayOffset }.first

  fun withDay(label: String, locale: Locale = Locale.getDefault()): ReminderSheetForm =
      dayOptions(locale).firstOrNull { it.first == label }?.let { copy(dayOffset = it.second) } ?: this

  private fun keepsOwner(existing: Reminder?): Boolean = existing != null && ownerId == existing.person

  /** The chosen owner, when enrolled on this Portal. */
  fun owner(existing: Reminder?, people: List<WhosTherePerson>): WhosTherePerson? =
      if (existing != null && ownerId == existing.person) ReminderVisibility.ownerOf(existing, people)
      else people.firstOrNull { it.id == ownerId }

  /** Who it is for, named as the lists name them ([ReminderVisibility.ownerLabel]). */
  fun ownerLabel(existing: Reminder?, people: List<WhosTherePerson>): String =
      if (existing?.person != null && keepsOwner(existing)) ReminderVisibility.ownerLabel(existing, people)
      else owner(existing, people)?.name ?: HOUSEHOLD

  /** The household, everyone enrolled here, and the saved owner when they are not. */
  fun ownerOptions(existing: Reminder?, people: List<WhosTherePerson>): List<String> =
      (listOf(HOUSEHOLD) + people.map { it.name } +
          listOfNotNull(existing?.takeIf { it.person != null }?.let { ReminderVisibility.ownerLabel(it, people) })).distinct()

  /** A person's choice of owner. The one it has now changes nothing; the saved one comes back as it was. */
  fun withOwner(label: String, existing: Reminder?, people: List<WhosTherePerson>): ReminderSheetForm {
    if (label == ownerLabel(existing, people)) return this
    if (existing?.person != null && label == ReminderVisibility.ownerLabel(existing, people))
      return copy(ownerId = existing.person, private = existing.private)
    val next = people.firstOrNull { it.name == label }
    return copy(ownerId = next?.id, private = ReminderVisibility.defaultPrivate(next))
  }

  fun mayBePrivate(existing: Reminder?, people: List<WhosTherePerson>): Boolean =
      owner(existing, people)?.let { ReminderVisibility.canBePrivate(it) } ?: (ownerId != null && keepsOwner(existing))

  /** The draft for [existing] (null adds), or what to tell the person. */
  fun save(existing: Reminder?, people: List<WhosTherePerson>, nowMs: Long, zone: TimeZone): Save {
    val untouched = dayOffset == openedOffset && time.trim() == openedTime
    val due = when {
      untouched -> savedDue
      dayOffset == null -> null
      else -> {
        val clock = if (time.isBlank()) null
            else ReminderTimeText.parse(time) ?: return Save.Problem("Type a time like 18:30 or 6:30 pm")
        ReminderDue.dueOn(openedDay, dayOffset, clock, nowMs, zone)
            ?: return Save.Problem("That time has passed. Pick a later time or another day.")
      }
    }
    val keepPrivate = private && mayBePrivate(existing, people)
    val owner = owner(existing, people)
    val draft = if (existing != null && keepsOwner(existing))
        ReminderDraft(title, existing.person, existing.personName.ifBlank { owner?.name.orEmpty() }, due, keepPrivate)
        else ReminderDraft(title, owner?.id, owner?.name.orEmpty(), due, keepPrivate)
    return if (ReminderOps.validate(draft, nowMs, existing?.dueMs) == null) Save.Problem(problem(draft)) else Save.Ready(draft)
  }

  /** Why [ReminderOps.validate] refused [draft]. */
  private fun problem(draft: ReminderDraft): String = when {
    ChoreText.clean(draft.title, ReminderLimits.TITLE_MAX) == null -> "Say what to remember"
    draft.person != null && draft.personName.isBlank() -> "This reminder’s owner has no name here. Pick who it’s for."
    else -> "That day is too far ahead. Pick another day."
  }

  companion object {
    const val ANOTHER_DAY = "Another day…"

    /** What the sheet says when the store refused to save. */
    fun refusal(code: String): String = when (code) {
      ReminderOps.MADE_PRIVATE -> "Not saved: this reminder was changed and is private now. Close this and open it again."
      ReminderOps.REASSIGNED -> "Not made private: this reminder is for someone else now. Close this and open it again."
      else -> "Couldn’t save the reminder. Try again."
    }

    /** Runs one change to the store. An exception is a refusal too: nothing was saved, and the person must hear it. [log] gets no title. */
    fun attempt(what: String, log: (String) -> Unit = { Log.w(TAG, it) }, change: () -> ReminderResult): ReminderResult {
      val r = runCatching(change).getOrElse { ReminderResult.Refused(it.javaClass.simpleName) }
      if (r is ReminderResult.Refused) log("reminder not $what: ${r.code}")
      return r
    }

    /** What the sheet says after Delete; null closes it. Deleted by somebody else a moment earlier is what was wanted. */
    fun deleteProblem(r: ReminderResult): String? =
        if (ReminderBannerState().answered(r).failed) "Couldn’t delete that. Try again." else null

    private const val TAG = "HearthpaneReminders"
    private const val HOUSEHOLD = "Home (everyone)"

    fun open(existing: Reminder?, forPerson: WhosTherePerson?, nowMs: Long, zone: TimeZone,
             use24: Boolean): ReminderSheetForm = ReminderSheetForm(
        title = existing?.title.orEmpty(), ownerId = if (existing != null) existing.person else forPerson?.id,
        private = existing?.private ?: ReminderVisibility.defaultPrivate(forPerson),
        openedDay = ReminderDue.dayOf(nowMs, zone), savedDue = existing?.dueMs,
        openedOffset = ReminderDue.dayOffsetOf(existing?.dueMs, nowMs, zone),
        openedTime = existing?.dueMs?.let { ReminderDue.clock(it, zone, use24) }.orEmpty())
  }
}

/** The Done of one row in a list of reminders: ticked at once, and back as it was when that couldn't be saved. Pure. */
internal data class ReminderTick(
    val ticked: Boolean = false,
    val failed: Boolean = false,
    /** Tells one failure from the next, so each is shown for its full time. */
    val tries: Int = 0,
) {
  fun tapped() = ReminderTick(ticked = true, tries = tries + 1)

  /** The text has been up long enough. */
  fun shown() = copy(failed = false)

  /** Saved, or gone meanwhile, it stays as it is: the store takes the row away. The same rule as on the banner. */
  fun answered(r: ReminderResult): ReminderTick =
      if (ReminderBannerState().answered(r).failed) copy(ticked = false, failed = true) else copy(failed = false)

  /** The banner's words, never the title. [short] where there is no room, or (a covered row) no box to try again with. */
  fun problem(short: Boolean = false): String? = when {
    !failed -> null
    short -> "Couldn’t save that."
    else -> "Couldn’t save that. Try again."
  }
}
