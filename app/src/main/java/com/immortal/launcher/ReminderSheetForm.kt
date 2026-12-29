/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import java.util.Locale
import java.util.TimeZone

/**
 * What [ReminderEditSheet] holds while it is open, and what it hands over to be saved. Pure.
 * The day and time it opened with are kept beside the current ones: while a person has changed neither, the saved due
 * time is handed back exactly, also when it has passed or lies beyond the day choices.
 */
internal data class ReminderSheetForm(
    val title: String,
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
) {
  sealed interface Save {
    data class Ready(val draft: ReminderDraft) : Save
    data class Problem(val message: String) : Save
  }

  /** The day choices; a saved day that is none of them is offered as its date. */
  fun dayOptions(locale: Locale = Locale.getDefault()): List<Pair<String, Int?>> =
      ReminderDue.dayOptions(openedDay, locale, openedOffset)

  fun dayLabel(locale: Locale = Locale.getDefault()): String = dayOptions(locale).first { it.second == dayOffset }.first

  fun withDay(label: String, locale: Locale = Locale.getDefault()): ReminderSheetForm =
      dayOptions(locale).firstOrNull { it.first == label }?.let { copy(dayOffset = it.second) } ?: this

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
    val owner = people.firstOrNull { it.id == ownerId }
    val remoteOwner = existing?.takeIf { it.person != null && it.person == ownerId && ReminderVisibility.ownerOf(it, people) == null }
    val draft = if (remoteOwner != null) ReminderDraft(title, remoteOwner.person, remoteOwner.personName, due, private)
        else ReminderDraft(title, owner?.id, owner?.name.orEmpty(), due, private && ReminderVisibility.canBePrivate(owner))
    return if (ReminderOps.validate(draft, nowMs, existing?.dueMs) == null) Save.Problem("Say what to remember") else Save.Ready(draft)
  }

  companion object {
    fun open(existing: Reminder?, forPerson: WhosTherePerson?, people: List<WhosTherePerson>, nowMs: Long, zone: TimeZone,
             use24: Boolean): ReminderSheetForm {
      val owner = if (existing == null) forPerson else ReminderVisibility.ownerOf(existing, people)
      return ReminderSheetForm(
          title = existing?.title.orEmpty(), ownerId = owner?.id,
          private = existing?.private ?: ReminderVisibility.defaultPrivate(owner),
          openedDay = ReminderDue.dayOf(nowMs, zone), savedDue = existing?.dueMs,
          openedOffset = ReminderDue.dayOffsetOf(existing?.dueMs, nowMs, zone),
          openedTime = existing?.dueMs?.let { ReminderDue.clock(it, zone, use24) }.orEmpty())
    }

    val Saver: Saver<ReminderSheetForm, Any> = listSaver<ReminderSheetForm, Any?>(
        save = { listOf(it.title, it.ownerId, it.private, it.openedDay, it.savedDue, it.openedOffset, it.openedTime, it.dayOffset, it.time) },
        restore = {
          ReminderSheetForm(it[0] as String, it[1] as String?, it[2] as Boolean, it[3] as Long, it[4] as Long?, it[5] as Int?,
              it[6] as String, it[7] as Int?, it[8] as String)
        })
  }
}
