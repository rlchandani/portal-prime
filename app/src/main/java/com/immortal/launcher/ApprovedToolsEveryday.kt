/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import java.text.DateFormatSymbols
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val EverydayInk: Color
  @Composable get() = LocalApprovedPalette.current.text
private val EverydaySecondary: Color
  @Composable get() = LocalApprovedPalette.current.secondary
private val EverydayRaised: Color
  @Composable get() = LocalApprovedPalette.current.surface2
private val EverydayDivider: Color
  @Composable get() = LocalApprovedPalette.current.divider
private val EverydayAccent: Color
  @Composable get() = LocalApprovedPalette.current.accent
private val EverydayAccentInk: Color
  @Composable get() {
    val palette = LocalApprovedPalette.current
    return if (palette.dark) palette.background else Color.White
  }
private val EverydayDanger: Color
  @Composable get() {
    val palette = LocalApprovedPalette.current
    return if (palette.dark) Color(0xFFE6B5BA) else palette.error
  }
private val EverydayDangerSurface: Color
  @Composable get() = if (LocalApprovedPalette.current.dark) Color(0xFF46383F) else Color(0xFFFBECEE)
private val EverydayIcons = listOf("📅", "🎂", "🎉", "✈️", "❤️", "🎄", "🏖️", "🎓", "💍", "🍼", "⭐", "🏠")
// Nine presets fill the 3 x 3 grid of the full-height panel (owner-approved 2026-12-04).
internal val EverydayTimerPresets = listOf(1, 3, 5, 10, 15, 30, 45, 60, 120)

/** "5 min", "1 hour", "2 hours". */
internal fun everydayPresetLabel(minutes: Int): String = when {
  minutes < 60 || minutes % 60 != 0 -> "$minutes min"
  minutes == 60 -> "1 hour"
  else -> "${minutes / 60} hours"
}
private val EverydayStorageMutex = Mutex()
private val LocalEverydayCollectionHeight = staticCompositionLocalOf { 576.dp }

/**
 * Each body is composed by the host's per-tool SaveableStateProvider. Only draft values
 * are saveable; persisted collections are refreshed through their existing Config API.
 */
@Composable
internal fun ToolsAlarmContent() {
  val context = LocalContext.current
  val appContext = context.applicationContext
  val load = rememberEverydayLoad { ShownAlarm.of(appContext) }
  val operations = rememberEverydayOperations()
  val paneActive = LocalApprovedLauncherPageActive.current
  var editing by rememberSaveable { mutableStateOf(false) }
  // Null until Change time is tapped, and again after Cancel or Save.
  var timeDraft by rememberSaveable(stateSaver = AlarmTimeDraftSaver) { mutableStateOf<AlarmTimeDraft?>(null) }
  val alarm = load.value?.config
  // Its settings can't be read: only turning it off is offered.
  val unread = load.value?.unread == true
  val facts by rememberAlarmFacts(paneActive)
  val use24 = facts?.use24 ?: remember { ImmortalSettings.use24HourClock(appContext) }
  val scope = rememberCoroutineScope()

  fun changeAlarm(change: (Context) -> AlarmConfig.Config, closeEditor: Boolean = false) {
    operations.run(ShownAlarm.NOT_SAVED, unreadable = ShownAlarm.CANT_CHANGE, task = {
      // The shared editor writes only the requested field and reads back after scheduling.
      change(appContext)
    }) { saved ->
      load.value = ShownAlarm(saved, unread = false)
      if (closeEditor) {
        editing = false
        timeDraft = null
      }
    }
  }

  val skip = alarm?.takeUnless { unread }?.let { AlarmSkipChoice.of(facts, MoreAlarms.Alarm(MoreAlarms.MAIN_ID, it)) }
  val refused = alarm?.let { AlarmWords.refused(facts, MoreAlarms.Alarm(MoreAlarms.MAIN_ID, it)) }
  // Owner-approved 2026-12-04 (tools-review/ux item 2): one full-height panel with a much larger time
  // and Repeat inside it, the other alarms filling the right-hand column.
  ToolsTwoPane(fill = true, left = {
    // Skipping adds a button and up to two lines, a refusal by Android two: they scroll where the panel is too short for them.
    EverydayPanel("Your next alarm", toolsFillWeight(), fill = true, scroll = skip != null || refused != null || unread) {
      EverydayLoadStatus(load)
      if (alarm != null) {
        EverydayValue(
            AlarmWords.time(alarm.hour, alarm.minute, use24),
            size = if (use24) 168 else 128, centered = true,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp))
        val next = remember(alarm, paneActive, facts, ClockChangeAlarms.revision) {
          if (paneActive) AlarmWords.upcoming(listOf(MoreAlarms.Alarm(MoreAlarms.MAIN_ID, alarm)), facts,
              System.currentTimeMillis()).single().nextMs else null
        }
        // Formatted once per change of the next trigger, not on every recomposition.
        val nextText = remember(next) {
          next?.let { "Next: " + SimpleDateFormat(if (use24) "EEE d MMM, HH:mm" else "EEE d MMM, h:mm a", Locale.getDefault()).format(Date(it)) }
        }
        if (unread) ToolsText(ShownAlarm.UNREAD)
        else if (nextText != null || refused == null) ToolsText(nextText ?: "This alarm is turned off", secondary = true,
            modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally))
        refused?.let { ToolsText(it) }
        SkippedRing(skip, enabled = !operations.busy) { operations.undoSkip(appContext, MoreAlarms.MAIN_ID) }
        facts?.let { f ->
          AlarmWords.snoozed(f)?.let { text ->
            EverydayActions {
              ToolsText(text)
              ToolsButton("Turn off snooze") { scope.turnOffSnoozes(appContext) }
            }
          }
          AlarmWords.missed(f)?.let { text ->
            EverydayActions {
              ToolsText(text)
              ToolsButton("OK") { scope.markMissedSeen(appContext) }
            }
          }
        }
        Spacer(toolsFillWeight())
        ToolsText("Repeat", secondary = true)
        Spacer(Modifier.height(12.dp))
        EverydayDayChips(alarm.days, enabled = !operations.busy && !unread) { day ->
          changeAlarm({ ToolsAlarmEdits.toggleDay(it, day) })
        }
        EverydayActions {
          ToolsButton("Change time", primary = true, enabled = !operations.busy && !unread) {
            timeDraft = AlarmTimeDraft.opened(timeDraft, alarm)
            operations.error = null
            editing = true
          }
          ToolsButton(if (alarm.enabled) "Turn off" else "Turn on", enabled = !operations.busy) {
            operations.run(ShownAlarm.NOT_SAVED, unreadable = ShownAlarm.CANT_CHANGE,
                task = { ToolsAlarmEdits.turn(appContext, !alarm.enabled) }) { (now, note) ->
              load.value = now
              operations.error = note
            }
          }
          SkipNextButton(skip, enabled = !operations.busy) { atMs -> skip?.let { operations.skipNext(appContext, it.alarm, atMs) } }
          ToolsButton("Preview ringing", enabled = !operations.busy) {
            context.startActivity(
                Intent(context, AlarmRingActivity::class.java).putExtra("tools_preview", true))
          }
        }
        EverydayError(operations.error)
      }
    }
  }, right = {
    ToolsOtherAlarmsPanel(toolsFillWeight(), fill = true, facts = facts)
  })

  val draft = timeDraft
  if (editing && alarm != null && draft != null) {
    val hour = draft.hour.hour()
    val minute = draft.minuteOfHour()
    EverydaySheet("Change alarm time", onDismiss = {
      // ToolsSheet also dismisses on lifecycle hiding. Preserve the valid draft until
      // explicit Cancel or a successful Save, so reopening cannot overwrite it.
      if (!operations.busy) editing = false
    }, actions = {
      ToolsButton("Cancel", enabled = !operations.busy) {
        editing = false
        timeDraft = null
      }
      ToolsButton("Save", primary = true, enabled = !operations.busy && hour != null && minute != null) {
        if (hour != null && minute != null) {
          changeAlarm({ ToolsAlarmEdits.setTime(it, hour, minute) }, closeEditor = true)
        }
      }
    }, aboveKeyboard = true) {
      AlarmTimeFields(draft.hour, draft.minute, use24, enabled = !operations.busy,
          fallbackHour = alarm.hour, fallbackMinute = alarm.minute,
          onHour = { edit -> timeDraft = timeDraft?.editHour(edit) },
          onMinute = { text -> timeDraft = timeDraft?.copy(minute = text) })
      EverydayError(operations.error)
    }
  }
}

@Composable
internal fun ToolsCountdownsContent() {
  val context = LocalContext.current.applicationContext
  val load = rememberEverydayLoad { CountdownConfig.load(context) }
  val operations = rememberEverydayOperations()
  val initialDate = remember { Calendar.getInstance() }
  var adding by rememberSaveable { mutableStateOf(false) }
  var addDraft by rememberSaveable(stateSaver = CountdownDraftSaver) { mutableStateOf(CountdownDraft.blank(initialDate)) }
  // Change has its own draft, so nothing typed there turns up in Add. The countdown is kept as it was when opened.
  var changing by rememberSaveable { mutableStateOf(false) }
  var opened by rememberSaveable(stateSaver = OpenedCountdownSaver) { mutableStateOf<CountdownConfig.Event?>(null) }
  var changeDraft by rememberSaveable(stateSaver = CountdownDraftSaver) { mutableStateOf(CountdownDraft.blank(initialDate)) }
  var removeId by rememberSaveable { mutableStateOf<Long?>(null) }
  var submitted by rememberSaveable { mutableStateOf(false) }
  val resume = rememberApprovedResume()
  val day by rememberWallClockDay(running = LocalApprovedLauncherPageActive.current)
  val derivedEvents = rememberCountdownDays(load.value, resume, day)
  val events = derivedEvents.orEmpty()

  fun openChange(event: CountdownConfig.Event) {
    // Reopened after the sheet was only closed, the same countdown keeps what was typed.
    if (event != opened) {
      opened = event
      changeDraft = CountdownDraft.of(event)
    }
    operations.error = null
    submitted = false
    changing = true
  }

  EverydayCollectionPanes(left = {
    EverydayPanel("Dates to look forward to") {
      EverydayLoadStatus(load)
      when {
        load.value == null -> Unit
        derivedEvents == null -> ToolsStatus("Preparing dates…")
        events.isEmpty() -> EverydayEmpty(
            "cal", "Make a date", "Birthdays, holidays, and the things that matter.")
        else -> EverydayCollection {
          itemsIndexed(events, key = { _, item -> item.first.id }) { index, (event, days) ->
            if (index > 0) EverydayDivider()
            CountdownRow(event, days, enabled = !operations.busy, onChange = { openChange(event) }) {
              operations.error = null
              removeId = event.id
            }
          }
        }
      }
      EverydayError(operations.error.takeUnless { adding || changing })
    }
  }, right = {
    EverydayPanel("Add a countdown") {
      ToolsText(
          "Choose a name, date, and icon. It will also be available to the Home countdown widget.",
          secondary = true)
      EverydayActions {
        ToolsButton("Add countdown", primary = true, enabled = load.value != null && !operations.busy) {
          operations.error = null
          submitted = false
          adding = true
        }
      }
    }
  })

  if (adding) {
    CountdownSheet("Add countdown", "Add countdown", addDraft, addDraft.error(), submitted, initialDate, operations,
        onEdit = { edit -> addDraft = edit(addDraft) },
        onDismiss = { adding = false }, onCancel = { adding = false }) {
      submitted = true
      addDraft.event()?.let { wanted ->
        operations.run("Couldn’t add the countdown. Try again.", task = {
          saveCountdown(context, wanted, opened = null) to CountdownConfig.load(context)
        }) { (outcome, saved) ->
          load.value = saved
          if (outcome == CountdownSave.SAVED) {
            adding = false
            addDraft = addDraft.copy(name = "")
            submitted = false
          } else {
            operations.error = outcome.message
          }
        }
      }
    }
  }
  opened?.takeIf { changing }?.let { original ->
    CountdownSheet("Change countdown", "Save", changeDraft, changeDraft.error(original), submitted, initialDate, operations,
        onEdit = { edit -> changeDraft = edit(changeDraft) },
        onDismiss = { changing = false; operations.error = null },
        onCancel = { changing = false; opened = null; operations.error = null }) {
      submitted = true
      changeDraft.event(original)?.let { wanted ->
        operations.run("Couldn’t save the countdown. Try again.", task = {
          saveCountdown(context, wanted, original) to CountdownConfig.load(context)
        }) { (outcome, saved) ->
          load.value = saved
          if (outcome == CountdownSave.SAVED) {
            changing = false
            opened = null
            submitted = false
          } else {
            operations.error = outcome.message
          }
        }
      }
    }
  }
  removeId?.let { id ->
    val selected = events.firstOrNull { it.first.id == id }?.first
    ToolsConfirm(
        "Remove countdown?",
        selected?.let { "Remove “${it.label}” from your countdowns?" } ?: "Remove this countdown?",
        confirmLabel = "Remove",
        onDismiss = { removeId = null },
        onConfirm = {
          removeId = null
          operations.run("Couldn’t remove the countdown. Try again.", task = {
            CountdownConfig.remove(context, id) to CountdownConfig.load(context)
          }) { (outcome, saved) ->
            load.value = saved
            operations.error = outcome.message
            removeId = null
          }
        },
    )
  }
}

/**
 * [saved] with the days to go; null until worked out. Ordered as [CountdownConfig.sorted]: the soonest first, then those
 * that are over, the latest first; dates that can't be read come last. Counted again on every return and new [day].
 */
@Composable
internal fun rememberCountdownDays(
    saved: List<CountdownConfig.Event>?, resume: Int, day: WallClockDay,
    worker: CoroutineContext = Dispatchers.Default, now: () -> Calendar = { Calendar.getInstance() },
): List<Pair<CountdownConfig.Event, Int?>>? {
  val today = remember(resume, day) { now() }
  val counted by produceState<List<Pair<CountdownConfig.Event, Int?>>?>(initialValue = null, key1 = saved, key2 = today) {
    value = saved?.let { events ->
      withContext(worker) {
        events.map { event ->
          event to ApprovedToolsEverydayValidation.countdownDaysUntil(event.month, event.day, event.year, today)
        }.sortedWith(compareBy(
            { (_, days) -> days == null }, { (_, days) -> days != null && days < 0 }, { (_, days) -> kotlin.math.abs(days ?: 0) }))
      }
    }
  }
  return counted
}

/** A saved countdown: Change and Remove beside the words, or below them where they don't fit. */
@Composable
private fun CountdownRow(
    event: CountdownConfig.Event, days: Int?, enabled: Boolean, onChange: () -> Unit, onRemove: () -> Unit,
) {
  val fontScale = LocalConfiguration.current.fontScale
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    if (CountdownText.buttonsBeside(maxWidth.value, fontScale)) {
      Row(
          Modifier.fillMaxWidth().heightIn(min = 100.dp).padding(vertical = 20.dp),
          horizontalArrangement = Arrangement.spacedBy(24.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        CountdownWords(event, days, Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { CountdownButtons(enabled, onChange, onRemove) }
      }
    } else {
      Column(Modifier.fillMaxWidth().padding(vertical = 20.dp)) {
        CountdownWords(event, days, Modifier.fillMaxWidth())
        EverydayActions { CountdownButtons(enabled, onChange, onRemove) }
      }
    }
  }
}

@Composable
private fun CountdownWords(event: CountdownConfig.Event, days: Int?, modifier: Modifier) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
    EverydayTitle("${event.emoji} ${event.label}")
    val phrase = when (days) {
      null -> "Check this saved date"
      0 -> "Today"
      1 -> "Tomorrow"
      else -> if (days > 0) "$days days to go" else "${-days} days ago"
    }
    ToolsText("$phrase · ${CountdownText.date(event.month, event.day, event.year)}", secondary = true)
  }
}

@Composable
private fun CountdownButtons(enabled: Boolean, onChange: () -> Unit, onRemove: () -> Unit) {
  ToolsButton("Change", enabled = enabled, onClick = onChange)
  ToolsButton("Remove", enabled = enabled, onClick = onRemove)
}

/** The Add and Change countdown sheet; [onEdit] applies one edit to the current draft. */
@Composable
private fun CountdownSheet(
    title: String, saveLabel: String, draft: CountdownDraft, draftError: String?, submitted: Boolean,
    initialDate: Calendar, operations: EverydayOperations, onEdit: ((CountdownDraft) -> CountdownDraft) -> Unit,
    onDismiss: () -> Unit, onCancel: () -> Unit, onSave: () -> Unit,
) {
  val enabled = !operations.busy
  EverydaySheet(title, onDismiss = { if (!operations.busy) onDismiss() }, actions = {
    ToolsButton("Cancel", enabled = enabled, onClick = onCancel)
    ToolsButton(saveLabel, primary = true, enabled = enabled, onClick = onSave)
  }, aboveKeyboard = true) {
    ToolsField("Name", draft.name, { text -> onEdit { it.copy(name = text) } })
    Spacer(Modifier.height(24.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
      Column(Modifier.weight(1f)) {
        EverydayNumberField("Month", draft.month, 1, 12, initialDate.get(Calendar.MONTH) + 1,
            wrap = true, enabled = enabled) { text -> onEdit { it.dated(month = text, today = Calendar.getInstance()) } }
      }
      Column(Modifier.weight(1f)) {
        EverydayNumberField("Day", draft.day, 1, 31, initialDate.get(Calendar.DAY_OF_MONTH),
            wrap = true, enabled = enabled) { text -> onEdit { it.dated(day = text, today = Calendar.getInstance()) } }
      }
    }
    Spacer(Modifier.height(20.dp))
    Row(
        Modifier.fillMaxWidth().heightIn(min = 68.dp)
            .toggleable(value = draft.yearly, role = Role.Checkbox,
                onValueChange = { yearly -> onEdit { it.repeating(yearly, Calendar.getInstance()) } }),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Checkbox(
          checked = draft.yearly, onCheckedChange = null,
          colors = CheckboxDefaults.colors(
              checkedColor = EverydayAccent, checkmarkColor = EverydayAccentInk,
              uncheckedColor = EverydaySecondary),
          modifier = Modifier.size(68.dp))
      ToolsText("Repeat every year")
    }
    if (!draft.yearly) {
      Spacer(Modifier.height(20.dp))
      EverydayNumberField("Year", draft.year, 2000, 2100, initialDate.get(Calendar.YEAR).coerceIn(2000, 2100),
          enabled = enabled) { text -> onEdit { it.withYear(text) } }
    }
    draft.nextIfOver(Calendar.getInstance())?.let { next ->
      Spacer(Modifier.height(20.dp))
      ToolsText(CountdownText.OVER, secondary = true)
      Spacer(Modifier.height(12.dp))
      ToolsButton(CountdownText.use(next), enabled = enabled) { onEdit { it.nextIfOver(Calendar.getInstance()) ?: it } }
    }
    Spacer(Modifier.height(24.dp))
    ToolsChoice("Icon", draft.emoji, EverydayIcons) { icon -> onEdit { it.copy(emoji = icon) } }
    if (draft.yearly && ApprovedToolsEverydayValidation.number(draft.month, 1, 12) == 2 &&
        ApprovedToolsEverydayValidation.number(draft.day, 1, 31) == 29) {
      Spacer(Modifier.height(20.dp))
      ToolsText("February 29 repeats in leap years.", secondary = true)
    }
    EverydayError(if (submitted) draftError ?: operations.error else operations.error)
  }
}

@Composable
internal fun ToolsConverterContent() {
  val context = LocalContext.current.applicationContext
  val owner = LocalLifecycleOwner.current
  val categories = remember { Converter.UNIT_CATEGORIES.map { it.first } + "Currency" }
  // Only the starting point: after a rotation the saveable state below wins.
  val lastUsed = remember { ConverterStore.load(context) }
  var category by rememberSaveable { mutableStateOf(lastUsed.category) }
  var from by rememberSaveable { mutableStateOf(lastUsed.from) }
  var to by rememberSaveable { mutableStateOf(lastUsed.to) }
  var input by rememberSaveable { mutableStateOf("1") }
  fun choose(next: ConverterChoice) {
    category = next.category
    from = next.from
    to = next.to
    ConverterStore.save(context, next)
  }
  val units = remember(category) { Converter.unitsOf(category).orEmpty() }
  val amount = remember(input) { ApprovedToolsEverydayValidation.converterValue(input) }
  var rate by remember(from, to) { mutableStateOf<CurrencyRate?>(null) }
  var rateLoading by remember(from, to) { mutableStateOf(false) }
  var retry by remember { mutableIntStateOf(0) }

  // Fetch a unit rate, not a conversion for every keystroke. Amount edits remain instant,
  // and only the synchronous Converter API's existing cache owns the exchange rates.
  LaunchedEffect(owner, category, from, to, retry) {
    if (category != "Currency" || from == to) return@LaunchedEffect
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      rateLoading = true
      try {
        rate = loadCurrencyRate(
            cached = { ToolsWork.load { Converter.freshExchangeRateSnapshot(context, from, to) } },
            fetch = { ToolsWork.load { Converter.exchangeRateSnapshot(context, from, to) } },
        )?.takeIf { it.value.isFinite() }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        rate = null
      } finally {
        rateLoading = false
      }
    }
  }
  val result = remember(category, from, to, amount, rate) {
    amount?.let { value ->
      when {
        category != "Currency" -> Converter.convert(category, from, to, value)
        from == to -> value
        else -> rate?.let { value * it.value }
      }?.takeIf { it.isFinite() }
    }
  }

  ToolsTwoPane(left = {
    EverydayPanel("Convert") {
      ToolsChoice("Category", category, categories) { selected ->
        if (selected != category) ConverterChoice.firstOf(selected)?.let { choose(it) }
      }
      Spacer(Modifier.height(24.dp))
      ToolsField("Value", input, { input = it }, numeric = true)
      Spacer(Modifier.height(24.dp))
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f)) { ToolsChoice("From", from, units) { choose(ConverterChoice(category, it, to)) } }
        Column(Modifier.weight(1f)) { ToolsChoice("To", to, units) { choose(ConverterChoice(category, from, it)) } }
      }
      EverydayActions {
        ToolsButton("Swap units") { choose(ConverterChoice(category, to, from)) }
      }
    }
  }, right = {
    EverydayPanel("Result") {
      when {
        amount == null -> ToolsText("Enter a valid number.")
        result != null -> EverydayValue(
            "${everydayFormatNumber(result)} $to", size = 90,
            modifier = Modifier.padding(top = 16.dp, bottom = 12.dp))
        category == "Currency" && rateLoading -> ToolsStatus("Getting exchange rates…")
        category == "Currency" && rate == null -> {
          ToolsText("No exchange rate available.")
          ToolsText("Connect to the internet to save a rate for this currency pair.", secondary = true)
          EverydayActions { ToolsButton("Try again") { retry++ } }
        }
        else -> ToolsText("This value is too large to convert.")
      }
      val resultRate = rate
      if (category == "Currency" && from != to && result != null && resultRate != null) {
        val locale = Locale.getDefault()
        val referenceDate = remember(resultRate.referenceDate, locale) {
          resultRate.referenceDate?.let {
            java.time.LocalDate.parse(it).format(
                java.time.format.DateTimeFormatter.ofLocalizedDate(
                    java.time.format.FormatStyle.MEDIUM).withLocale(locale))
          }
        }
        ToolsText(
            "${if (resultRate.saved) "Saved ECB rate" else "ECB reference rate"} · " +
                (referenceDate ?: "reference date unavailable"),
            secondary = true)
      }
      Spacer(Modifier.height(20.dp))
      ToolsText(
          when {
            category != "Currency" -> "Calculated on the device. No internet needed."
            from == to -> "No exchange rate needed for the same currency."
            else -> "Uses ECB reference rates. The device can reuse its last saved rates offline."
          },
          secondary = true)
    }
  })
}

/** Sunday–Saturday chips for an alarm's repeat days (Calendar's 1-based days); shared by Repeat and Add alarm. */
@Composable
internal fun EverydayDayChips(selected: Set<Int>, enabled: Boolean, onToggle: (Int) -> Unit) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    // Calendar uses 1-based Sunday–Saturday, unlike the mock's 0-based browser days.
    listOf("S", "M", "T", "W", "T", "F", "S").forEachIndexed { index, label ->
      val day = index + Calendar.SUNDAY
      val isOn = day in selected
      val fullDay = DateFormatSymbols(Locale.getDefault()).weekdays[day]
      Surface(
          onClick = { onToggle(day) },
          enabled = enabled,
          shape = RoundedCornerShape(16.dp),
          color = if (isOn) EverydayAccent else EverydayRaised,
          contentColor = if (isOn) EverydayAccentInk else EverydayInk,
          modifier = Modifier.weight(1f).heightIn(min = 68.dp).semantics {
            contentDescription = fullDay
            stateDescription = if (isOn) "Selected" else "Not selected"
          },
          border = androidx.compose.foundation.BorderStroke(1.dp, EverydayDivider),
      ) {
        Text(
            label, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
            fontSize = 24.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 16.dp))
      }
    }
  }
}

/** One line in half a sheet, also at font scale 1.3: above the keyboard of a turned Mini there is no room for a second. */
internal fun numberFieldReason(min: Int, max: Int): String = "Use $min to $max."

/** Numbers are draft fields in the parent sheet; only its final action persists changes. */
@Composable
internal fun EverydayNumberField(
    title: String, value: String, min: Int, max: Int, fallback: Int,
    wrap: Boolean = false, enabled: Boolean = true,
    /** Numbers up to this one are no error either; [max] is still what the field asks for. */
    alsoTo: Int = max,
    /** The field had the focus and lost it. */
    onLeft: () -> Unit = {},
    /** Replaces the plain step of − (false) and + (true). */
    onStep: ((Boolean) -> Unit)? = null,
    onChange: (String) -> Unit,
) {
  fun step(increase: Boolean) {
    if (onStep != null) onStep(increase)
    else onChange(ApprovedToolsEverydayValidation.stepNumber(value, fallback, min, max, increase = increase, wrap = wrap))
  }
  val error = if (ApprovedToolsEverydayValidation.number(value, min, maxOf(max, alsoTo)) == null)
      numberFieldReason(min, max) else null
  var typing by remember { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().onFocusChanged {
    val left = typing && !it.hasFocus
    typing = it.hasFocus
    if (left) onLeft()
  }) {
    ToolsField(title, value, onChange, numeric = true, integer = true, enabled = enabled)
    EverydayFieldError(error, typing)
  }
  Spacer(Modifier.height(16.dp))
  Row(
      Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    ToolsButton("−", enabled = enabled,
        modifier = Modifier.semantics { contentDescription = "Decrease $title" }) {
      step(increase = false)
    }
    ToolsText("$min–$max", secondary = true, modifier = Modifier.weight(1f))
    ToolsButton("+", enabled = enabled,
        modifier = Modifier.semantics { contentDescription = "Increase $title" }) {
      step(increase = true)
    }
  }
}

/**
 * An [EverydayError] right under a [ToolsField], scrolled clear of the keyboard together with what is typed there. The
 * field's title is not asked for: above the keyboard of a turned Mini there is no room for all three. [typing]: the
 * field has the focus.
 */
@Composable
internal fun EverydayFieldError(error: String?, typing: Boolean) {
  if (error == null) return
  val message = remember { BringIntoViewRequester() }
  var height by remember { mutableIntStateOf(0) }
  val density = LocalDensity.current
  FieldErrorShown(error, typing) {
    val (line, padding) = with(density) { TOOLS_FIELD_LINE.toPx() to TOOLS_FIELD_PADDING.toPx() }
    fieldErrorViews(line, padding, height.toFloat()).forEach { message.bringIntoView(it) }
  }
  Box(Modifier.fillMaxWidth().bringIntoViewRequester(message).onSizeChanged { height = it.height }) { EverydayError(error) }
}

/**
 * Calls [show] for each new [error], and again when typing starts in the field that still has it: the keyboard makes the
 * sheet small then. Not when the typing ends, or starts in another field, which would be scrolled away.
 */
@Composable
internal fun FieldErrorShown(error: String, typing: Boolean, show: suspend () -> Unit) {
  var shown by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(error, typing) {
    if (!typing && error == shown) return@LaunchedEffect
    withFrameNanos { } // measured and placed first
    shown = error
    show()
  }
}

/**
 * What to bring into view, in this order, for a message of height [message] under a field whose text is [line] high, with
 * [padding] below it. Measured from the message's top. First the typed text with the message. Where that doesn't fit,
 * Compose may stop at either end of it, so then the typed text alone: it stays, and the message fills the rest.
 */
internal fun fieldErrorViews(line: Float, padding: Float, message: Float): List<Rect> {
  val typed = Rect(0f, -(padding + line), 1f, -padding)
  return listOf(typed.copy(bottom = message), typed)
}

/** Capture the finite workspace height before ToolsTwoPane's scroll introduces infinity. */
@Composable
internal fun EverydayCollectionPanes(
    left: @Composable ColumnScope.() -> Unit, right: @Composable ColumnScope.() -> Unit,
    /** Full-height panels ([ToolsTwoPane] fill mode); the list keeps its captured height limit. */
    fill: Boolean = false,
) {
  val configuration = LocalConfiguration.current
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val panelOverhead = (64f + 20f + 39f * configuration.fontScale).dp
    val available = if (constraints.hasBoundedHeight) (maxHeight - panelOverhead).coerceAtLeast(68.dp)
      else (configuration.screenHeightDp * 0.45f).coerceAtLeast(240f).dp
    CompositionLocalProvider(LocalEverydayCollectionHeight provides available) {
      ToolsTwoPane(fill = fill, left = left, right = right)
    }
  }
}

/** ToolsTwoPane's children are vertically unbounded; apply the captured limit to the list. */
@Composable
internal fun EverydayCollection(content: LazyListScope.() -> Unit) {
  LazyColumn(
      modifier = Modifier.fillMaxWidth().heightIn(max = LocalEverydayCollectionHeight.current),
      state = rememberLazyListState(), content = content)
}

/** The shared primitives own their framing; this inner column owns the mock's body spacing. */
@Composable
internal fun EverydayPanel(
    title: String, modifier: Modifier = Modifier,
    /** Span the height its parent gives (a weighted panel in [ToolsTwoPane] fill mode). */
    fill: Boolean = false,
    /** With [fill]: scroll the content inside the panel when it is taller (a list that may grow). */
    scroll: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
  ToolsPanel(title, modifier, fill = fill) {
    val fills = fill && LocalToolsPaneFills.current
    if (fills && scroll) BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
      // At least as tall as the panel, so a weighted spacer still pushes the last buttons to the bottom.
      Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight), content = content)
    } else Column(if (fills) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth(), content = content)
  }
}

@Composable
internal fun EverydaySheet(
    title: String, onDismiss: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    aboveKeyboard: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
  ToolsSheet(title, onDismiss, actions, aboveKeyboard) { Column(Modifier.fillMaxWidth(), content = content) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EverydayActions(content: @Composable () -> Unit) {
  FlowRow(
      Modifier.fillMaxWidth().padding(top = 24.dp),
      horizontalArrangement = Arrangement.spacedBy(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
  ) { content() }
}

@Composable
internal fun EverydayValue(
    text: String, size: Int, modifier: Modifier = Modifier, centered: Boolean = false,
) {
  Text(
      text, modifier = modifier, color = EverydayInk, fontFamily = FontFamily.SansSerif,
      fontSize = size.sp, lineHeight = (size * 1.1f).sp,
      fontWeight = FontWeight.Normal, letterSpacing = (if (size >= 90) -2 else -1).sp,
      textAlign = if (centered) TextAlign.Center else TextAlign.Start)
}

@Composable
internal fun EverydayTitle(text: String, modifier: Modifier = Modifier) {
  Text(
      text, modifier = modifier, color = EverydayInk, fontFamily = FontFamily.SansSerif,
      fontSize = 26.sp, lineHeight = 35.sp, fontWeight = FontWeight.Medium)
}

@Composable
internal fun EverydayDivider() {
  Box(Modifier.fillMaxWidth().height(1.dp).background(EverydayDivider))
}

@Composable
internal fun EverydayEmpty(icon: String, title: String, message: String) {
  Column(
      Modifier.fillMaxWidth().heightIn(min = 320.dp).padding(horizontal = 32.dp, vertical = 40.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
  ) {
    androidx.compose.foundation.Image(
        painter = androidx.compose.ui.res.painterResource(approvedIconResource(icon)),
        contentDescription = null,
        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(EverydayAccent),
        modifier = Modifier.size(64.dp))
    EverydayTitle(title)
    ToolsText(message, secondary = true)
  }
}

@Composable
internal fun EverydayError(error: String?) {
  if (error != null) {
    Text(
        error, color = EverydayDanger, fontFamily = FontFamily.SansSerif,
        fontSize = 22.sp, lineHeight = 32.sp,
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .background(EverydayDangerSurface, RoundedCornerShape(14.dp))
            .border(1.dp, EverydayDanger.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
            .padding(horizontal = 20.dp, vertical = 16.dp))
  }
}

private fun everydayFormatNumber(value: Double): String {
  val magnitude = kotlin.math.abs(value)
  return if (magnitude >= 1_000_000_000 || (magnitude != 0.0 && magnitude < 0.0001))
    String.format(Locale.getDefault(), "%.6g", value)
  else NumberFormat.getNumberInstance(Locale.getDefault()).apply {
    maximumFractionDigits = 6
  }.format(value)
}

@Composable
internal fun <T> rememberEverydayLoad(loader: () -> T): EverydayLoad<T> {
  val owner = LocalLifecycleOwner.current
  val currentLoader by rememberUpdatedState(loader)
  val load = remember { EverydayLoad<T>() }
  LaunchedEffect(owner, load.retry) {
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      load.refresh {
        withContext(Dispatchers.IO) {
          EverydayStorageMutex.withLock { currentLoader() }
        }
      }
    }
  }
  return load
}

@Composable
private fun <T> EverydayLoadStatus(load: EverydayLoad<T>) {
  if (load.error == null) {
    if (load.value == null) ToolsStatus("Loading…")
  } else {
    EverydayError(load.error)
    EverydayActions {
      ToolsButton(if (load.loading) "Trying…" else "Try again", enabled = !load.loading) { load.retry++ }
    }
  }
}

internal class EverydayOperations(private val scope: CoroutineScope) {
  var busy by mutableStateOf(false)
    private set
  var error by mutableStateOf<String?>(null)

  /** [unreadable] is said instead when the saved alarms can't be read: then trying again doesn't help. */
  fun <T> run(errorMessage: String, unreadable: String = errorMessage, task: () -> T, onSuccess: (T) -> Unit) {
    if (busy) return
    busy = true
    error = null
    scope.launch {
      try {
        // A user's explicit save/start/cancel must finish its persistence + scheduling even
        // if they switch tools while it runs. No display job survives the composition.
        val result = withContext(Dispatchers.IO + NonCancellable) {
          EverydayStorageMutex.withLock { task() }
        }
        onSuccess(result)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (e: Exception) {
        error = if (e is AlarmsUnreadableException) unreadable else errorMessage
      } finally {
        busy = false
      }
    }
  }
}

@Composable
internal fun rememberEverydayOperations(): EverydayOperations {
  val scope = rememberCoroutineScope()
  return remember(scope) { EverydayOperations(scope) }
}
