/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The spoken morning summary: short sentences, only what is known, no symbols the voice would
 * read oddly. Pure; [BriefingBuilder] decides whether it is spoken at all (setting, quiet hours).
 */
internal object BriefingSpeech {
  fun summary(
      inputs: BriefingInputs,
      today: List<CalendarFeed.Event>?,
      routine: BriefingRoutine?,
      time: String,
  ): String = listOfNotNull(
      "${BriefingCopy.greeting(inputs.greeting, inputs.name)}. It's $time.",
      weather(inputs),
      calendar(inputs, today),
      list(inputs.listItems),
      timers(inputs.timers),
      routine?.let { "${it.name} starts at ${BriefingCopy.clockOfMinute(it.startMinute, inputs.use24Hour)}." },
  ).joinToString(" ")

  /**
   * The personal summary: their name, their day, and their reminders only while private items show
   * (alone). A private event is "something private" while hidden.
   */
  fun personal(
      inputs: BriefingInputs,
      p: BriefingPersonalInputs,
      today: List<PersonalEvent>?,
      routine: BriefingRoutine?,
      time: String,
  ): String = listOfNotNull(
      "${BriefingCopy.greeting(inputs.greeting, p.name)}. It's $time.",
      weather(inputs),
      personalCalendar(inputs, p, today),
      if (p.hidePrivate || p.reminders.isEmpty()) null else reminders(p.reminders),
      timers(inputs.timers),
      routine?.let { "${it.name} starts at ${BriefingCopy.clockOfMinute(it.startMinute, inputs.use24Hour)}." },
  ).joinToString(" ")

  private fun personalCalendar(inputs: BriefingInputs, p: BriefingPersonalInputs, today: List<PersonalEvent>?): String? {
    if ((p.events as? BriefingPart.Ready)?.value == null) return null
    if (today.isNullOrEmpty()) return if (p.eventsUnavailable) BriefingCopy.CALENDAR_UNREAD_SPOKEN else "Nothing on your calendar today."
    val first = today.first()
    val name = if (first.private && p.hidePrivate) "something private" else first.title
    val firstText = spokenEvent(name, first.startMillis, first.endMillis, first.allDay, inputs)
    val count = if (today.size == 1) "One thing on your calendar today" else "${today.size} things on your calendar today"
    return "$count, starting with $firstText."
  }

  private fun spokenEvent(name: String, startMs: Long, endMs: Long, allDay: Boolean, inputs: BriefingInputs): String = when {
    allDay -> name
    BriefingBuilder.begunEarlier(startMs, allDay, inputs) -> "$name, which goes on ${BriefingBuilder.until(endMs, inputs)}"
    else -> "$name at ${BriefingCopy.clock(startMs, inputs.zone, inputs.locale, inputs.use24Hour)}"
  }

  private fun reminders(items: List<String>): String {
    val names = BriefingCopy.joinNames(items.take(BriefingBuilder.MAX_LIST_NAMES))
    val more = if (items.size > BriefingBuilder.MAX_LIST_NAMES) ", and more" else ""
    return "You have ${BriefingCopy.plural(items.size, "reminder")}: $names$more."
  }

  private fun weather(inputs: BriefingInputs): String? {
    val w = (inputs.weather as? BriefingPart.Ready)?.value ?: return null
    val unit = if (inputs.fahrenheit) "degrees Fahrenheit" else "degrees"
    val now = "It's ${w.temp} $unit and ${BriefingCopy.condition(w.code).lowercase()}"
    val range = if (w.high != null && w.low != null) ", with a high of ${w.high} and a low of ${w.low}" else ""
    val rain = w.rainChance?.let { " Chance of rain: $it percent." } ?: ""
    return "$now$range.$rain"
  }

  private fun calendar(inputs: BriefingInputs, today: List<CalendarFeed.Event>?): String? {
    if ((inputs.events as? BriefingPart.Ready)?.value == null) return null
    if (today.isNullOrEmpty()) return if (inputs.eventsUnavailable) BriefingCopy.CALENDAR_UNREAD_SPOKEN else "Nothing on the calendar today."
    val first = today.first()
    // Worded as in the personal summary.
    val name = if (first.title == WhosThereContent.PRIVATE_LABEL) "something private" else first.title
    val firstText = spokenEvent(name, first.startMillis, first.endMillis, first.allDay, inputs)
    val count = if (today.size == 1) "One thing on the calendar today" else "${today.size} things on the calendar today"
    return "$count, starting with $firstText."
  }

  private fun list(items: List<String>): String? {
    if (items.isEmpty()) return null
    val names = BriefingCopy.joinNames(items.take(BriefingBuilder.MAX_LIST_NAMES))
    val more = if (items.size > BriefingBuilder.MAX_LIST_NAMES) ", and more" else ""
    return "The shared list has ${BriefingCopy.plural(items.size, "item")}: $names$more."
  }

  private fun timers(timers: List<BriefingTimer>): String? {
    if (timers.isEmpty()) return null
    val parts = timers.sortedBy { it.remainingMs }.map { t ->
      val state = if (t.paused) "paused with ${BriefingCopy.spokenRemaining(t.remainingMs)} left"
          else "${BriefingCopy.spokenRemaining(t.remainingMs)} left"
      "${t.name}, $state"
    }
    val lead = if (timers.size == 1) "One timer is set" else "${timers.size} timers are set"
    return "$lead: ${parts.joinToString("; ")}."
  }
}
