/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.runtime.saveable.listSaver
import java.util.Calendar

/** How saving a countdown ended; [message] is what to tell the household when nothing was saved. */
internal enum class CountdownSave(val message: String?) {
  SAVED(null),
  GONE("This countdown is gone. Nothing was saved."),
  CHANGED("This countdown was changed somewhere else. Nothing was saved. Close this and open it again."),
  UNREADABLE("Your saved countdowns can’t be read. Nothing was saved, so they are not overwritten."),
}

/** What is typed and tapped for one countdown, in Tools and in Settings, until it is saved or cancelled. */
internal data class CountdownDraft(
    val name: String,
    val emoji: String,
    val month: String,
    val day: String,
    val year: String,
    val yearly: Boolean,
    /** The year as saved or typed. [year] differs from it only while the edited date does not come in that year. */
    val chosenYear: String = year,
) {
  /**
   * Why this can't be saved, or null. What is untouched since it was [opened] is accepted as it is saved, so an old
   * countdown with a long name or a year outside today's range can still be changed. [tidyName] is Tools' name rule
   * (trimmed, at most 80 characters); Settings keeps a name as typed.
   */
  fun error(opened: CountdownConfig.Event? = null, tidyName: Boolean = true): String? {
    if (name.isBlank()) return "Enter a name."
    val checkedName = if (tidyName && name != opened?.label) name else "Kept"
    return if (keepsDateOf(opened)) ApprovedToolsEverydayValidation.countdownError(checkedName, 1, 1, 0)
    else ApprovedToolsEverydayValidation.countdownDraftError(checkedName, month, day, year, yearly)
  }

  /** The countdown to save, or null while there is an [error]. A new one gets its id when it is added. */
  fun event(opened: CountdownConfig.Event? = null, tidyName: Boolean = true): CountdownConfig.Event? {
    if (error(opened, tidyName) != null) return null
    return CountdownConfig.Event(
        id = opened?.id ?: 0L,
        label = if (tidyName && name != opened?.label) name.trim() else name,
        emoji = emoji,
        month = month.toIntOrNull() ?: return null,
        day = day.toIntOrNull() ?: return null,
        year = if (yearly) 0 else year.toIntOrNull() ?: return null,
    )
  }

  /**
   * Yearly or once. Once keeps a chosen year that is still ahead; otherwise it offers the next time this date comes, as
   * seen from [today]: next year when it has passed, the next leap year for 29 February.
   */
  fun repeating(yearly: Boolean, today: Calendar): CountdownDraft {
    if (yearly) return copy(yearly = true)
    return copy(yearly = false, year = comingYear(today) ?: today.get(Calendar.YEAR).coerceIn(2000, 2100).toString())
  }

  /**
   * The month or day edited. A one-time date that is then over, or not in that year (29 February), moves to the next
   * time it comes, by the rule of [repeating]. Half typed or impossible, it keeps its year for now.
   */
  fun dated(month: String = this.month, day: String = this.day, today: Calendar): CountdownDraft {
    val edited = copy(month = month, day = day)
    return if (yearly || edited == this) edited else edited.copy(year = edited.comingYear(today) ?: year)
  }

  /** The year typed by hand. */
  fun withYear(year: String): CountdownDraft = copy(year = year, chosenYear = year)

  /** With the year this one-time date comes next, when it is over; null while it is ahead, yearly or half typed. */
  fun nextIfOver(today: Calendar): CountdownDraft? {
    val once = year.toIntOrNull()?.takeIf { !yearly && it >= FIRST_WHOLE_YEAR } ?: return null
    val days = CountdownDates.daysUntil(month.toIntOrNull() ?: return null, day.toIntOrNull() ?: return null, once, today)
    return if (days == null || days >= 0) null else comingYear(today)?.let { withYear(it) }
  }

  /** [chosenYear] while the date is still ahead in it, else the year it comes next; null for a date that never comes. */
  private fun comingYear(today: Calendar): String? {
    if (comesIn(chosenYear.toIntOrNull(), today)) return chosenYear
    val thisYear = today.get(Calendar.YEAR)
    // At most eight years between two leap years, across a century without one.
    return (thisYear..thisYear + 8).firstOrNull { comesIn(it, today) }?.coerceIn(2000, 2100)?.toString()
  }

  private fun comesIn(year: Int?, today: Calendar): Boolean {
    if (year == null || year <= 0) return false
    val days = CountdownDates.daysUntil(month.toIntOrNull() ?: return false, day.toIntOrNull() ?: return false, year, today)
    return days != null && days >= 0
  }

  private fun keepsDateOf(opened: CountdownConfig.Event?): Boolean =
      opened != null && CountdownDates.isRealDate(opened.month, opened.day, opened.year) &&
          month == opened.month.toString() && day == opened.day.toString() &&
          if (yearly) opened.year == 0 else year == opened.year.toString()

  /** Saved across rotation as plain text; [ofParts] reads it back. */
  fun parts(): List<String> = listOf(name, emoji, month, day, year, yearly.toString(), chosenYear)

  companion object {
    /** Below this a year is still being typed: 2, 20, 202. */
    private const val FIRST_WHOLE_YEAR = 1000

    /** The Add form as it first opens: a birthday, today, every year. */
    fun blank(today: Calendar) = CountdownDraft("", "🎂", (today.get(Calendar.MONTH) + 1).toString(),
        today.get(Calendar.DAY_OF_MONTH).toString(), year = "", yearly = true)

    /** The Change form filled in from [saved]. A yearly one has no year until it is made to happen once ([repeating]). */
    fun of(saved: CountdownConfig.Event) = CountdownDraft(saved.label, saved.emoji,
        saved.month.toString(), saved.day.toString(),
        if (saved.year > 0) saved.year.toString() else "", yearly = saved.year <= 0)

    fun ofParts(parts: List<String>): CountdownDraft? = if (parts.size != 7) null
        else CountdownDraft(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5].toBoolean(), parts[6])
  }
}

/** Adds [wanted], or saves it over the countdown that was [opened]. */
internal fun saveCountdown(
    context: Context, wanted: CountdownConfig.Event, opened: CountdownConfig.Event?,
): CountdownSave =
    if (opened != null) CountdownConfig.change(context, opened, wanted)
    else CountdownConfig.add(context, wanted.label, wanted.emoji, wanted.month, wanted.day, wanted.year)

/** The countdown a Change form was opened with, as plain text; an empty list is none. */
internal fun countdownParts(event: CountdownConfig.Event?): List<String> =
    if (event == null) emptyList()
    else listOf(event.id.toString(), event.label, event.emoji, event.month.toString(), event.day.toString(), event.year.toString())

internal fun countdownOfParts(parts: List<String>): CountdownConfig.Event? {
  if (parts.size != 6) return null
  return CountdownConfig.Event(
      id = parts[0].toLongOrNull() ?: return null, label = parts[1], emoji = parts[2],
      month = parts[3].toIntOrNull() ?: return null, day = parts[4].toIntOrNull() ?: return null,
      year = parts[5].toIntOrNull() ?: return null)
}

internal val CountdownDraftSaver = listSaver<CountdownDraft, String>(
    save = { it.parts() }, restore = { CountdownDraft.ofParts(it) })

internal val OpenedCountdownSaver = listSaver<CountdownConfig.Event?, String>(
    save = { countdownParts(it) }, restore = { countdownOfParts(it) })
