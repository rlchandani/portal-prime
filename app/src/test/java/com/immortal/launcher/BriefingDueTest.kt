/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.BriefingDueSettings
import com.immortal.launcher.settings.SettingsPresentation
import com.immortal.launcher.settings.SettingsSyncCatalog
import com.immortal.launcher.settings.effectiveScope
import java.io.File
import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mockStatic

/** The household morning page's reminders and countdowns: whose, which, how many, never spoken, and their switch. */
class BriefingDueTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val hour = 3_600_000L

  /** Tuesday 17 November 2026, 07:05 UTC. */
  private val now = 1_794_899_100_000L
  private val midnight = now - 7 * hour - 5 * 60_000L

  private fun reminder(id: String, title: String, dueMs: Long?, person: String? = null, private: Boolean = false,
      done: Boolean = false, deleted: Boolean = false) =
      Reminder(id, title, person, if (person == null) "" else "Maya", dueMs, done, private, "Kitchen", midnight, 1L, "kitchen", deleted)

  private fun countdown(label: String, month: Int, day: Int, year: Int = 0, emoji: String = "🎂") =
      CountdownConfig.Event(label.hashCode().toLong(), label, emoji, month, day, year)

  private fun due(reminders: List<Reminder> = emptyList(), countdowns: List<CountdownConfig.Event> = emptyList()) =
      BriefingDue.from(ReminderState(reminders.associateBy { it.id }), countdowns)

  private fun inputs(due: BriefingDue, use24: Boolean = true) = BriefingInputs(nowMs = now, zone = utc, locale = Locale.US,
      use24Hour = use24, name = "Sam", weather = BriefingPart.Ready(BriefingWeather(12, 2, 15, 6, 20)),
      events = BriefingPart.Ready(emptyList()), listItems = listOf("Milk"), speakOn = true, due = due)

  private fun page(due: BriefingDue, use24: Boolean = true) = BriefingBuilder.build(inputs(due, use24))

  private fun Briefing.lines(kind: BriefingSectionKind): List<String>? = sections.firstOrNull { it.kind == kind }?.lines

  private fun reminderLines(vararg reminders: Reminder) = page(due(reminders.toList())).lines(BriefingSectionKind.REMINDERS)

  private fun countdownLines(vararg events: CountdownConfig.Event) =
      page(due(countdowns = events.toList())).lines(BriefingSectionKind.COUNTDOWNS)

  // --- reminders ---

  @Test fun todaysComeFirstAlsoWhenPastTheirTimeThenOlderOnes() {
    val shown = reminderLines(
        reminder("a", "Water the plants", midnight + 18 * hour),
        reminder("b", "Bins out", midnight + 6 * hour),
        reminder("c", "Pay the plumber", midnight - 30 * hour),
        reminder("d", "Tomorrow's thing", midnight + 24 * hour),
        reminder("e", "Whenever", null))
    assertEquals(listOf("Overdue  Bins out", "18:00  Water the plants", "Overdue  Pay the plumber"), shown)
  }

  @Test fun aPileOfOldOnesNeverHidesTodays() {
    val old = (1..4).map { reminder("o$it", "Old $it", midnight - it * 24 * hour) }
    assertEquals(listOf("9:00  Bins out", "Overdue  Old 1", "Overdue  Old 2", "and 2 more"),
        reminderLines(*old.toTypedArray(), reminder("t", "Bins out", midnight + 9 * hour)))
  }

  @Test fun aDayOf25Or23HoursEndsAtItsOwnMidnight() {
    val berlin = TimeZone.getTimeZone("Europe/Berlin")
    fun ms(time: String) = ZonedDateTime.parse(time).toInstant().toEpochMilli()
    fun pageAt(time: String, due: BriefingDue) = BriefingBuilder.build(inputs(due).copy(nowMs = ms(time), zone = berlin))
    val autumn = pageAt("2026-10-25T07:00:00+01:00", due(listOf(
        reminder("a", "The night before", ms("2026-10-24T23:30:00+02:00")),
        reminder("b", "Just after midnight", ms("2026-10-25T00:30:00+02:00")),
        reminder("c", "Late", ms("2026-10-25T23:30:00+01:00")),
        reminder("d", "Tomorrow", ms("2026-10-26T00:30:00+01:00"))), listOf(countdown("Leo", 10, 26))))
    assertEquals(listOf("Overdue  Just after midnight", "23:30  Late", "Overdue  The night before"),
        autumn.lines(BriefingSectionKind.REMINDERS))
    assertEquals(listOf("Tomorrow  🎂 Leo"), autumn.lines(BriefingSectionKind.COUNTDOWNS))
    val spring = pageAt("2027-03-28T07:00:00+02:00", due(listOf(
        reminder("a", "Late", ms("2027-03-28T23:30:00+02:00")),
        reminder("b", "Tomorrow", ms("2027-03-29T00:30:00+02:00"))), listOf(countdown("Leo", 3, 29))))
    assertEquals(listOf("23:30  Late"), spring.lines(BriefingSectionKind.REMINDERS))
    assertEquals(listOf("Tomorrow  🎂 Leo"), spring.lines(BriefingSectionKind.COUNTDOWNS))
  }

  @Test fun theLastMinuteOfTodayStillCounts() {
    assertEquals(listOf("23:59  Lock up"), reminderLines(reminder("a", "Lock up", midnight + 24 * hour - 60_000L)))
  }

  @Test fun theTimeFollowsTheClockSetting() {
    val b = page(due(listOf(reminder("a", "Water the plants", midnight + 18 * hour))), use24 = false)
    assertEquals(listOf("6:00 PM  Water the plants"), b.lines(BriefingSectionKind.REMINDERS))
  }

  @Test fun fiveDueShowThreeAndTheRestAsANumber() {
    val five = (1..5).map { reminder("r$it", "Job $it", midnight + (8 + it) * hour) }
    assertEquals(listOf("9:00  Job 1", "10:00  Job 2", "11:00  Job 3", "and 2 more"), reminderLines(*five.toTypedArray()))
    assertEquals("exactly three need no number", 3, reminderLines(*five.take(3).toTypedArray())!!.size)
  }

  @Test fun doneAndDeletedRemindersAreGone() {
    assertNull(reminderLines(
        reminder("a", "Done", midnight + 9 * hour, done = true),
        reminder("b", "Deleted", midnight + 9 * hour, deleted = true)))
  }

  @Test fun aPersonsOrPrivateReminderIsNeitherShownNorCounted() {
    val hidden = listOf(
        reminder("a", "Secret one", nine, person = "p1", private = true),
        reminder("b", "Secret two", nine, person = "p1"),
        reminder("c", "Secret three", nine, private = true),
        reminder("d", "Private: secret four", nine),
        reminder("e", "Secret five 🔒", nine),
        reminder("f", "Secret six #private", nine))
    assertNull(reminderLines(*hidden.toTypedArray()))
    val b = page(due(hidden + reminder("g", "Bins out", nine)))
    assertEquals(listOf("9:00  Bins out"), b.lines(BriefingSectionKind.REMINDERS))
    assertFalse(b.toString(), b.toString().contains("secret", ignoreCase = true))
  }

  // --- countdowns ---

  @Test fun birthdaysOfTodayAndTomorrowShowAndTheDayAfterDoesNot() {
    assertEquals(listOf("Today  🎂 Grandma", "Tomorrow  🎂 Leo"),
        countdownLines(countdown("Nina", 11, 19), countdown("Leo", 11, 18), countdown("Grandma", 11, 17)))
    assertNull(countdownLines(countdown("Nina", 11, 19)))
  }

  @Test fun aOneTimeDateCountsOnlyInItsOwnYear() {
    assertEquals(listOf("Tomorrow  ✈️ Trip"),
        countdownLines(countdown("Trip", 11, 18, 2026, "✈️"), countdown("Next year", 11, 18, 2027), countdown("Over", 11, 16, 2026)))
  }

  @Test fun tomorrowIsFoundAcrossTheNewYear() {
    val newYearsEve = 1_798_704_000_000L // Thursday 31 December 2026, 08:00 UTC
    val b = BriefingBuilder.build(inputs(due(countdowns = listOf(countdown("New year", 1, 1)))).copy(nowMs = newYearsEve))
    assertEquals(listOf("Tomorrow  🎂 New year"), b.lines(BriefingSectionKind.COUNTDOWNS))
  }

  @Test fun theDayIsTheLocalOne() {
    // 07:05 UTC on the 17th is still the 16th in Honolulu.
    val b = BriefingBuilder.build(inputs(due(countdowns = listOf(countdown("Grandma", 11, 17))))
        .copy(zone = TimeZone.getTimeZone("Pacific/Honolulu")))
    assertEquals(listOf("Tomorrow  🎂 Grandma"), b.lines(BriefingSectionKind.COUNTDOWNS))
  }

  @Test fun aPrivateCountdownIsLeftOut() = assertNull(countdownLines(countdown("Private: surprise party", 11, 17)))

  // --- the page around them ---

  @Test fun withoutAnythingDueThePageIsAsBefore() {
    assertEquals(listOf(BriefingSectionKind.WEATHER, BriefingSectionKind.CALENDAR, BriefingSectionKind.LIST),
        page(BriefingDue.NONE).sections.map { it.kind })
    assertEquals(page(BriefingDue.NONE), page(due()))
  }

  private val full get() = due(listOf(reminder("a", "Bins out", midnight + 9 * hour)), listOf(countdown("Grandma", 11, 17)))

  @Test fun theSpokenTextIsUnchanged() {
    val b = page(full)
    assertTrue(b.sections.map { it.kind }.containsAll(listOf(BriefingSectionKind.REMINDERS, BriefingSectionKind.COUNTDOWNS)))
    assertEquals("Good morning, Sam. It's 7:05. It's 12 degrees and partly cloudy, with a high of 15 and a low of 6." +
        " Chance of rain: 20 percent. Nothing on the calendar today. The shared list has 1 item: Milk.", b.spoken)
    assertEquals(page(BriefingDue.NONE).spoken, b.spoken)
  }

  @Test fun guestsSeeNeither() {
    listOf<(GuestContent) -> Boolean>({ true }, { it == GuestContent.CALENDAR }, { it == GuestContent.HOUSEHOLD_LIST }).forEach { hides ->
      val b = BriefingBuilder.build(inputs(full).forGuests(hides))
      assertNull(b.lines(BriefingSectionKind.REMINDERS))
      assertNull(b.lines(BriefingSectionKind.COUNTDOWNS))
    }
    assertEquals("back when they leave", full, inputs(full).forGuests { false }.due)
  }

  @Test fun aPersonsOwnPageStaysAsItWas() {
    val mine = BriefingPersonalInputs("Maya", hidePrivate = false, events = BriefingPart.Ready(emptyList()), reminders = listOf("Call the bank"))
    assertEquals(BriefingBuilder.build(inputs(BriefingDue.NONE).copy(personal = mine)),
        BriefingBuilder.build(inputs(full).copy(personal = mine)))
  }

  // --- while the page is open ---

  private val nine = midnight + 9 * hour
  private val bins = reminder("a", "Bins out", nine)
  private fun stateOf(vararg reminders: Reminder) = ReminderState(reminders.associateBy { it.id })

  /** Collects the page's source like the open page does; [step] changes things and awaits what is shown. */
  private fun whileOpen(on: Flow<Boolean>, reminders: Flow<ReminderState>, countdowns: Flow<List<CountdownConfig.Event>>,
      failures: MutableList<String> = mutableListOf(), step: suspend (shows: suspend (BriefingDue) -> Unit) -> Unit) = runBlocking {
    withTimeout(10_000) {
      val latest = MutableStateFlow<BriefingDue?>(null)
      val page = launch { BriefingDue.watch(on, reminders, countdowns) { what, _ -> failures += what }.collect { latest.value = it } }
      step { wanted -> latest.first { it == wanted } }
      page.cancel()
    }
  }

  @Test fun aReminderThatStopsBeingForEveryoneLeavesTheOpenPage() {
    listOf(
        bins.copy(person = "p1", personName = "Maya"),
        bins.copy(private = true),
        bins.copy(title = "Private: bins out"),
        bins.copy(done = true),
        bins.copy(deleted = true),
    ).forEach { changed ->
      val state = MutableStateFlow(stateOf(bins))
      whileOpen(flowOf(true), state, flowOf(emptyList())) { shows ->
        shows(due(listOf(bins)))
        state.value = stateOf(changed)
        shows(BriefingDue.NONE)
      }
    }
  }

  @Test fun aReminderPutOffAndANewCountdownAreFollowed() {
    val state = MutableStateFlow(stateOf(bins))
    val events = MutableStateFlow(emptyList<CountdownConfig.Event>())
    val later = bins.copy(dueMs = nine + 24 * hour)
    whileOpen(flowOf(true), state, events) { shows ->
      shows(due(listOf(bins)))
      state.value = stateOf(later)
      shows(due(listOf(later)))
      events.value = listOf(countdown("Grandma", 11, 17))
      shows(due(listOf(later), events.value))
    }
    assertNull("put off to tomorrow", page(due(listOf(later))).lines(BriefingSectionKind.REMINDERS))
  }

  @Test fun theSwitchCountsWhileThePageIsOpenAndOffCollectsNothing() {
    val on = MutableStateFlow(false)
    var collected = 0
    whileOpen(on, flow { collected++; emit(stateOf(bins)) }, flow { collected++; emit(emptyList()) }) { shows ->
      shows(BriefingDue.NONE)
      assertEquals(0, collected)
      on.value = true
      shows(due(listOf(bins)))
      on.value = false
      shows(BriefingDue.NONE)
    }
  }

  @Test fun oneStoreThatFailsLeavesTheOtherShown() {
    val failures = mutableListOf<String>()
    val grandma = listOf(countdown("Grandma", 11, 17))
    whileOpen(flowOf(true), flow { error("broken") }, flowOf(grandma), failures) { it(due(countdowns = grandma)) }
    whileOpen(flowOf(true), flowOf(stateOf(bins)), flow { error("broken") }, failures) { it(due(listOf(bins))) }
    assertEquals(listOf("reminders", "countdowns"), failures)
  }

  // --- countdowns as saved ---

  private fun savedCountdowns(raw: String) =
      PrefsPortal().also { it.prefs(CountdownConfig.PREFS).edit().putString("events", raw).apply() }

  @Test fun countdownsThatCannotBeReadShowNothing() {
    mockStatic(Log::class.java).use {
      assertEquals(emptyList<CountdownConfig.Event>(), CountdownConfig.loadDated(savedCountdowns("not json").context))
    }
  }

  @Test fun aCountdownWithoutItsMonthOrDayIsNotFirstOfJanuaryAndStaysAsSaved() {
    val portal = savedCountdowns("""[{"id":1,"label":"No day","month":5},{"id":2,"label":"No month","day":7},
        {"id":3,"label":"Words","month":"May","day":7},{"id":4,"label":"Leo","emoji":"L","month":1,"day":1}]""")
    fun dated() = CountdownConfig.loadDated(portal.context).map { it.label }
    assertEquals(listOf("Leo"), dated())
    assertEquals("Tools still lists them, to change or remove", 4, CountdownConfig.load(portal.context).size)
    // Saving another countdown must not turn the stand-in into a date.
    assertEquals(CountdownSave.SAVED, CountdownConfig.add(portal.context, "New", "N", 3, 4, 0))
    assertEquals(listOf("Leo", "New"), dated())
    val saved = JSONArray(portal.prefs(CountdownConfig.PREFS).getString("events", null))
    assertEquals(5, saved.length())
    assertFalse(saved.getJSONObject(0).has("day"))
    assertEquals(5, saved.getJSONObject(0).getInt("month"))
    assertFalse(saved.getJSONObject(1).has("month"))
    assertEquals("May", saved.getJSONObject(2).getString("month"))
    // Giving it a date makes it count.
    val opened = CountdownConfig.load(portal.context).first()
    assertEquals(CountdownSave.SAVED, CountdownConfig.change(portal.context, opened, opened.copy(day = 9)))
    assertEquals(listOf("No day", "Leo", "New"), dated())
    // So does saving it as it was shown.
    val words = CountdownConfig.load(portal.context)[2]
    assertEquals(CountdownSave.SAVED, CountdownConfig.change(portal.context, words, words))
    assertEquals(listOf("No day", "Words", "Leo", "New"), dated())
  }

  // --- the switch ---

  @Test fun itIsOffUntilSomebodyTurnsItOnAndOffReadsNothing() {
    val context = PrefsPortal().context
    var reads = 0
    val state = ReminderState(mapOf("a" to reminder("a", "Bins out", midnight + 9 * hour)))
    val load = {
      BriefingDue.load(context, { reads++; state }, { reads++; listOf(countdown("Grandma", 11, 17)) })
    }
    assertEquals(BriefingDue.NONE, load())
    assertEquals(0, reads)
    assertEquals(setOf("enabled"), BriefingDueSettings.domain.apply(context, JSONObject().put("enabled", true)))
    assertEquals(full, load())
    assertEquals(2, reads)
  }

  @Test fun theSwitchIsExperimentalOnThisPortalOnlyAndExplainsItself() {
    val spec = BriefingDueSettings.domain.specs.single() as BoolSpec<*>
    assertSame(FeatureRegistry.BRIEFING_DUE, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.BRIEFING_DUE.stage)
    assertNull(FeatureRegistry.BRIEFING_DUE.evidenceVersion)
    assertFalse(spec.effectiveScope.synced)
    assertTrue("briefingdue.enabled" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(SettingsPageIds.ALARMS, settingsControlHome("briefingdue.enabled"))
    assertEquals(spec.help, SettingsPresentation.conciseHelp("briefingdue", spec.key, spec.help))
  }

  /** The loader needs a whole Portal to run, so only its call is checked here. */
  @Test fun theLoaderFillsItThroughTheSwitch() {
    fun source(name: String) = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.exists() }.resolve(name).readText()
    val loader = source("BriefingLoader.kt")
    assertTrue("due = BriefingDue.load(app," in loader)
    assertTrue("reminders = flow { ReminderStore.ensureLoaded(app); emitAll(ReminderStore.state) }" in loader)
    assertTrue("BriefingLoader.due(context).collect { due -> inputs = inputs?.copy(due = due) }" in source("BriefingActivity.kt"))
  }
}
