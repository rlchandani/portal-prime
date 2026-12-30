/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.util.Calendar
import java.util.GregorianCalendar
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/** A household reminder with a due time, already cleared for the shared page by [BriefingDue.from]. */
internal data class BriefingReminder(val title: String, val dueMs: Long)

/**
 * What the household's morning page adds when [BriefingDueConfig] is on: the household's reminders that are due today or
 * overdue, and the countdowns that are today or tomorrow. Only on screen: [BriefingSpeech] never reads them, and a
 * recognised person's own page ([BriefingPersonalBuilder]) doesn't show them.
 */
internal data class BriefingDue(
    val reminders: List<BriefingReminder> = emptyList(),
    val countdowns: List<CountdownConfig.Event> = emptyList(),
) {
  companion object {
    const val MAX_LINES = 3
    const val REMINDERS_HEADING = "Reminders"
    const val COUNTDOWNS_HEADING = "Countdowns"
    val NONE = BriefingDue()

    /** Reads neither source while the switch is off. Off the main thread. */
    fun load(context: Context, reminders: () -> ReminderState, countdowns: () -> List<CountdownConfig.Event>): BriefingDue =
        if (BriefingDueConfig.load(context).enabled) from(reminders(), countdowns()) else NONE

    /**
     * [from] again after every change. Neither source is collected while the switch is off. A source that fails is
     * empty and told to [failed]; the other one goes on.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun watch(on: Flow<Boolean>, reminders: Flow<ReminderState>, countdowns: Flow<List<CountdownConfig.Event>>,
        failed: (what: String, error: Throwable) -> Unit): Flow<BriefingDue> =
        on.distinctUntilChanged().flatMapLatest { enabled ->
          if (!enabled) flowOf(NONE)
          else combine(
              reminders.catch { failed("reminders", it); emit(ReminderState()) },
              countdowns.catch { failed("countdowns", it); emit(emptyList()) },
          ) { state, events -> from(state, events) }
        }.distinctUntilChanged()

    /**
     * Only what the whole household may read: never a person's reminder, never a private one, and nothing whose title is
     * marked private ([WhosThereContent.isPrivate]). Those are left out, not counted. Pure.
     */
    fun from(state: ReminderState, countdowns: List<CountdownConfig.Event>) = BriefingDue(
        reminders = state.live.filter { it.open && it.household && !it.private && !WhosThereContent.isPrivate(it.title) }
            .sortedWith(ReminderVisibility.order)
            .mapNotNull { r -> r.dueMs?.let { BriefingReminder(r.title, it) } },
        countdowns = countdowns.filterNot { WhosThereContent.isPrivate(it.label) },
    )

    /**
     * Today's, earliest first and those already past their time too, then the overdue ones of earlier days, newest
     * first: a pile of old ones never pushes today's off the page. Null when there are none.
     */
    fun remindersSection(inputs: BriefingInputs): BriefingSection? {
      fun day(ms: Long) = ReminderDue.dayOf(ms, inputs.zone)
      val today = day(inputs.nowMs)
      val shown = inputs.due.reminders.filter { day(it.dueMs) == today }.sortedBy { it.dueMs } +
          inputs.due.reminders.filter { day(it.dueMs) < today }.sortedByDescending { it.dueMs }
      val lines = shown.map { r ->
        val time = if (r.dueMs < inputs.nowMs) "Overdue"
            else BriefingCopy.clock(r.dueMs, inputs.zone, inputs.locale, inputs.use24Hour)
        "$time  ${r.title}"
      }
      return section(BriefingSectionKind.REMINDERS, REMINDERS_HEADING, lines)
    }

    /** Today's, then tomorrow's, the day first so that a long name can't cut it off; null when there are none. */
    fun countdownsSection(inputs: BriefingInputs): BriefingSection? {
      // Saved dates are Gregorian, whatever calendar the locale uses.
      val now: Calendar = GregorianCalendar(inputs.zone).apply { timeInMillis = inputs.nowMs }
      val lines = CountdownConfig.sorted(inputs.due.countdowns, now).filter { it.daysUntil(now) in 0..1 }
          .map { "${if (it.daysUntil(now) == 0) "Today" else "Tomorrow"}  ${"${it.emoji} ${it.label}".trim()}" }
      return section(BriefingSectionKind.COUNTDOWNS, COUNTDOWNS_HEADING, lines)
    }

    private fun section(kind: BriefingSectionKind, heading: String, lines: List<String>): BriefingSection? {
      if (lines.isEmpty()) return null
      val more = lines.size - MAX_LINES
      return BriefingSection(kind, heading, lines.take(MAX_LINES) + listOfNotNull("and $more more".takeIf { more > 0 }))
    }
  }
}
