/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.LocalDate

/** How far a new feature has been proven. The label is always shown as text, never as colour alone. */
enum class FeatureStage(val label: String) {
  /** Built and unit-tested. Nobody has watched it work on a Portal yet. */
  EXPERIMENTAL("Experimental"),
  /** Works on a real Portal; still being lived with. */
  TESTING("Testing"),
  /** Proven on a named release and date ([FeatureStatus.evidenceVersion], [FeatureStatus.evidenceDate]). */
  STABLE("Stable"),
}

/**
 * What Settings says about one new feature, beside its switch.
 *
 * @param note one plain sentence: what has been checked, or what is still missing.
 * @param evidenceVersion the release it was proven on, e.g. "1.380". Required for [FeatureStage.STABLE].
 * @param evidenceDate the day it was proven, as yyyy-mm-dd. Required for [FeatureStage.STABLE].
 */
data class FeatureStatus(
    val id: String,
    val title: String,
    val stage: FeatureStage,
    val note: String,
    val evidenceVersion: String? = null,
    val evidenceDate: String? = null,
) {
  /** The sentence under the label, with its evidence when there is some. */
  val detail: String
    get() {
      val evidence = listOfNotNull(evidenceVersion?.let { "version $it" }, evidenceDate).joinToString(", ")
      return if (evidence.isEmpty()) note else "$note Checked: $evidence."
    }

  /** Read out by TalkBack, and shown where there is no room for a label (the phone remote). */
  val spoken: String get() = "Status: ${stage.label}. $detail"
}

/**
 * Every new feature that ships switched off, with its status. Add one entry per feature, starting at
 * [FeatureStage.EXPERIMENTAL], and pass it to the feature's `BoolSpec(feature = …)`. Move it up only
 * with evidence from a real Portal; [problems] fails the build when Stable has none.
 */
object FeatureRegistry {
  val HOME_ASSISTANT_EXTRAS =
      FeatureStatus(
          id = "ha_extras",
          title = "Extra sensors and volume",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests pass; it has not been tried on a Portal with Home Assistant yet.")

  val WORLD_CLOCK_SEARCH =
      FeatureStatus(
          id = "world_clock_search",
          title = "World clock city search",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests pass; nobody has searched for a city on a Portal yet.")

  val DIGITAL_WORLD_CLOCK =
      FeatureStatus(
          id = "digital_world_clock",
          title = "Digital world clock widget",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests pass; it has not been on a Portal's Home yet.")

  val SPOKEN_ANNOUNCEMENTS =
      FeatureStatus(
          id = "spoken_announcements",
          title = "Spoken announcements",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests pass; nobody has listened to it on a Portal yet.")

  val SWIPE_PHOTOS =
      FeatureStatus(
          id = "swipe_photos",
          title = "Swipe photos",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests pass; nobody has swiped a photo on a Portal yet.")

  val PHOTO_DATE =
      FeatureStatus(
          id = "photo_date",
          title = "Photo date",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests pass; nobody has checked the dates against real photos on a Portal yet.")

  val LARGE_WEATHER =
      FeatureStatus(
          id = "large_weather",
          title = "Larger weather",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests pass; nobody has read it across a room on a Portal yet.")

  val RAIN_CHANCE =
      FeatureStatus(
          id = "rain_chance",
          title = "Chance of rain",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has seen it on a Portal's Home yet.")

  val WAVE_PHOTO =
      FeatureStatus(
          id = "wave_photo",
          title = "Wave for next photo",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Not reliable yet: a Portal+ turned the camera off after about 7 seconds in our tests, and " +
              "\"Hey Jarvis\" can't listen while the camera is on.")

  val ROOM_PICTURE =
      FeatureStatus(
          id = "room_picture",
          title = "Pictures for Home Assistant",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Not tried with a real Home Assistant yet, and nobody has checked it on a Portal. Over the " +
              "Portal’s own screensaver a press first switches to Hearthpane’s photos; overnight, over a pinned app or " +
              "when the Portal reports nobody there it does nothing.")

  val SKIP_NEXT_RING =
      FeatureStatus(
          id = "skip_next_ring",
          title = "Skip the next ring",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has slept through a skipped ring on a Portal yet.")

  val NOTE_ON_HOME =
      FeatureStatus(
          id = "note_on_home",
          title = "Show the note from Tools on Home",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has left a note this way on a Portal yet.")

  val WEATHER_FULL =
      FeatureStatus(
          id = "weather_full",
          title = "Weather in full",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has opened it on a Portal yet.")

  val NEWS_SOURCE =
      FeatureStatus(
          id = "news_source",
          title = "Source and age under headlines",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has seen it on a Portal's Home yet.")

  val CALENDAR_WEEK =
      FeatureStatus(
          id = "calendar_week",
          title = "The coming week",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has opened it on a Portal yet.")

  val TOMORROW_CARD =
      FeatureStatus(
          id = "tomorrow_card",
          title = "Tomorrow card in the evening",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has opened it on a Portal yet.")

  val COUNTDOWN_CARD =
      FeatureStatus(
          id = "countdown_card",
          title = "Countdown widget",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; it has not been on a Portal's Home yet.")

  val QUESTION_CARD =
      FeatureStatus(
          id = "question_card",
          title = "Question of the day widget",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; it has not been on a Portal's Home yet.")

  val REMINDER_LATER =
      FeatureStatus(
          id = "reminder_later",
          title = "Later buttons on a due reminder",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has put a reminder off this way on a Portal yet.")

  val TIMER_FAVOURITES =
      FeatureStatus(
          id = "timer_favourites",
          title = "Timers you use often",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has started a timer this way on a Portal yet.")

  val BRIEFING_DUE =
      FeatureStatus(
          id = "briefing_due",
          title = "Reminders and birthdays in the briefing",
          stage = FeatureStage.EXPERIMENTAL,
          note = "Automated tests cover it; nobody has seen it on a Portal's Good morning page yet.")

  val all: List<FeatureStatus> =
      listOf(HOME_ASSISTANT_EXTRAS, WORLD_CLOCK_SEARCH, DIGITAL_WORLD_CLOCK, SPOKEN_ANNOUNCEMENTS, SWIPE_PHOTOS,
          PHOTO_DATE, LARGE_WEATHER, RAIN_CHANCE, WAVE_PHOTO, ROOM_PICTURE, SKIP_NEXT_RING,
          NOTE_ON_HOME,
          WEATHER_FULL,
          NEWS_SOURCE,
          CALENDAR_WEEK,
          TOMORROW_CARD,
          COUNTDOWN_CARD,
          REMINDER_LATER,
          TIMER_FAVOURITES,
          QUESTION_CARD,
          BRIEFING_DUE)

  /** Not a registered switch (someone has to use, add or allow them here); their status is shown where they are found. */
  val withoutSwitch: Set<FeatureStatus> = setOf(WORLD_CLOCK_SEARCH, DIGITAL_WORLD_CLOCK, ROOM_PICTURE, COUNTDOWN_CARD,
      QUESTION_CARD)

  /** Why [entries] may not ship; empty when they are fine. */
  fun problems(entries: List<FeatureStatus>): List<String> = buildList {
    entries.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach { add("$it: listed twice") }
    entries.forEach { e ->
      if (e.id.isBlank() || e.title.isBlank()) add("${e.id}: needs an id and a title")
      if (!e.note.trim().endsWith(".")) add("${e.id}: the note must be a full sentence")
      if (e.evidenceDate != null && runCatching { LocalDate.parse(e.evidenceDate) }.isFailure)
          add("${e.id}: the evidence date must be yyyy-mm-dd")
      if (e.stage == FeatureStage.STABLE && (e.evidenceVersion.isNullOrBlank() || e.evidenceDate.isNullOrBlank()))
          add("${e.id}: Stable needs an evidence version and date")
    }
  }
}
