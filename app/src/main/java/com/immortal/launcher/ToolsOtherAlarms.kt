/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.immortal.launcher.jarvis.AlarmDays
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val SAVE_ERROR = "Couldn’t save the alarm. Try again."
private const val FULL = "You have ${MoreAlarms.MAX} other alarms. Remove one to add another."
private const val GONE = "This alarm is gone."
private const val UNREADABLE = "Your other alarms can’t be read right now, so none can be added. Restart the Portal and try again."
private const val CANT_CHANGE = "Your other alarms can’t be read right now, so they can’t be changed. Restart the Portal and try again."
private const val DIFFERENT = "This alarm was changed. Check the list."
private const val MAX_LABEL = 40

/**
 * The Add and Change alarm sheets' draft: what was typed and tapped, kept across recomposition until Save or Cancel.
 * [pm] says how [hour] is read ([AlarmHourDraft]).
 */
internal data class OtherAlarmDraft(val hour: String = "7", val minute: String = "0", val days: Set<Int> = emptySet(),
    val label: String = "", val pm: Boolean? = null) {
  val typedHour: AlarmHourDraft get() = AlarmHourDraft(hour, pm)

  /** The alarm to add, or null while the hour or minute isn't a valid number. Pure. */
  fun config(): AlarmConfig.Config? {
    val h = typedHour.hour() ?: return null
    val m = ApprovedToolsEverydayValidation.number(minute, 0, 59) ?: return null
    return AlarmConfig.Config(true, h, m, label.trim().take(MAX_LABEL).ifEmpty { "Alarm" }, days)
  }

  /**
   * [opened] with this draft's edits, still on or off as it was; null while the time isn't valid. A label too long for
   * the field is kept whole unless it was edited. Pure.
   */
  fun changed(opened: AlarmConfig.Config): AlarmConfig.Config? {
    val edited = config() ?: return null
    return edited.copy(enabled = opened.enabled, label = if (label == of(opened).label) opened.label else edited.label)
  }

  fun editHour(edit: (AlarmHourDraft) -> AlarmHourDraft): OtherAlarmDraft =
      edit(typedHour).let { copy(hour = it.text, pm = it.pm) }

  fun toggled(day: Int) = copy(days = if (day in days) days - day else days + day)

  /** Saved across rotation as plain text; [ofParts] reads it back. */
  fun parts(): List<String> = listOf(hour, minute, label) + days.sorted().map { it.toString() } +
      listOfNotNull(pm?.let { if (it) PM else AM })

  companion object {
    private const val AM = "AM"
    private const val PM = "PM"

    /** The Change sheet filled in from [saved]; the default label is an empty field, as in Add. */
    fun of(saved: AlarmConfig.Config) = OtherAlarmDraft(saved.hour.toString(), saved.minute.toString(), saved.days,
        if (saved.label == "Alarm") "" else saved.label.take(MAX_LABEL))

    fun ofParts(parts: List<String>): OtherAlarmDraft? = if (parts.size < 3) null
        else OtherAlarmDraft(parts[0], parts[1], parts.drop(3).mapNotNull { it.toIntOrNull() }.toSet(), parts[2],
            pm = when (parts.drop(3).lastOrNull()) { AM -> false; PM -> true; else -> null })
  }
}

private val OtherAlarmDraftSaver = listSaver<OtherAlarmDraft, String>(
    save = { it.parts() }, restore = { OtherAlarmDraft.ofParts(it) })

/**
 * Saves [config] over the alarm that was [opened] and re-arms the other alarms; its snooze stays. Nothing is changed or
 * re-armed when that alarm is gone or no longer the same ([MoreAlarms.changed]).
 */
internal fun saveChangedAlarm(context: Context, opened: MoreAlarms.Alarm, config: AlarmConfig.Config): MoreAlarms.Change {
  var result: MoreAlarms.Change = MoreAlarms.Change.Gone
  AlarmScheduler.resaving(context, opened.id,
      reschedule = { if (result is MoreAlarms.Change.Saved) AlarmScheduler.rescheduleMore(context) }) { forgetSkip ->
    MoreAlarms.edit(context) { all ->
      val change = MoreAlarms.changed(all, opened.id, config, opened.config)
      result = change
      if (change is MoreAlarms.Change.Saved) {
        forgetSkip()
        change.alarms
      } else all
    }
  }
  return result
}

/** Saves and arms a new alarm. False, with nothing changed, when the list can't be read. */
internal fun addOtherAlarm(context: Context, config: AlarmConfig.Config): Boolean {
  var added = false
  try {
    MoreAlarms.edit(context) { all -> MoreAlarms.add(all, config)?.also { added = true } ?: all }
  } catch (_: AlarmsUnreadableException) {
    return false
  }
  check(added) { "no free alarm slot" }
  AlarmScheduler.rescheduleMore(context)
  return true
}

/**
 * The way out when a restart doesn't make the list readable: whatever other alarms are still armed go off, and new ones
 * can be added. One saved meanwhile stays.
 */
internal fun removeUnreadableAlarms(context: Context) {
  val kept = MoreAlarms.edit(context, always = true) { it }.map { it.id }
  for (id in 1..MoreAlarms.MAX) if (id !in kept) AlarmScheduler.cancelSnooze(context, id)
  AlarmScheduler.rescheduleMore(context)
}

/** Why a change was not saved; null when it was. Pure. */
internal fun changeError(change: MoreAlarms.Change): String? = when (change) {
  is MoreAlarms.Change.Saved -> null
  MoreAlarms.Change.Gone -> GONE
  MoreAlarms.Change.Different -> DIFFERENT
}

/** The Change sheet's line for an alarm that was off when it opened. Pure. */
internal fun changeNote(opened: AlarmConfig.Config): String? =
    if (opened.enabled) null else "This alarm is off. Saving won’t turn it on."

/**
 * The alarm a hidden Change sheet was opened on, when [tapped] is still that alarm and its draft can be kept; null for a
 * fresh draft. On if it was on then or is now: a ring hides the sheet and turns a one-time alarm off. Pure.
 */
internal fun keptOpened(held: MoreAlarms.Alarm?, tapped: MoreAlarms.Alarm): MoreAlarms.Alarm? {
  if (held == null) return null
  val on = held.config.enabled || tapped.config.enabled
  return held.copy(config = held.config.copy(enabled = on)).takeIf { it == tapped.copy(config = tapped.config.copy(enabled = on)) }
}

/** "On weekdays · Gym", "Once": the repeat, then the label when it isn't the default. Pure. */
internal fun otherAlarmSubtitle(c: AlarmConfig.Config): String {
  val repeat = AlarmDays.spoken(c.days).ifEmpty { "once" }.replaceFirstChar { it.uppercase() }
  return if (c.label.isBlank() || c.label == "Alarm") repeat else "$repeat · ${c.label}"
}

/**
 * Tools › Alarm's "Other alarms": the alarms beyond the main one ([MoreAlarms], added by Jarvis), each with its time,
 * repeat and label, Change, Turn on/off and Remove (asks first). Laid out like Tools › Timers' running list; it stacks under
 * Repeat in a narrow pane, so it fits the Portal+ and the Mini either way up. Saved edits re-arm only these alarms.
 * [facts] says which of them can skip a ring, or do.
 */
@Composable
internal fun ToolsOtherAlarmsPanel(modifier: Modifier = Modifier, fill: Boolean = false, facts: AlarmWords.Facts? = null) {
  val context = LocalContext.current.applicationContext
  val operations = rememberEverydayOperations()
  val use24 = facts?.use24 ?: remember { ImmortalSettings.use24HourClock(context) }
  var revision by remember { mutableStateOf(0) }
  DisposableEffect(context) {
    val stop = MoreAlarms.observe(context) { revision++ }
    onDispose { stop() }
  }
  val alarms by produceState<List<MoreAlarms.Alarm>?>(null, revision) {
    value = withContext(Dispatchers.IO) { runCatching { MoreAlarms.load(context) }.getOrDefault(emptyList()) }
  }
  val unread by produceState(false, revision) {
    value = withContext(Dispatchers.IO) { MoreAlarms.wouldLose(context) }
  }
  var removeId by rememberSaveable { mutableStateOf<Int?>(null) }
  var removingUnread by rememberSaveable { mutableStateOf(false) }
  var adding by rememberSaveable { mutableStateOf(false) }
  var addDraft by rememberSaveable(stateSaver = OtherAlarmDraftSaver) { mutableStateOf(OtherAlarmDraft()) }
  // Change has its own draft, so nothing typed there turns up in Add. The alarm is kept as it was when opened.
  var changing by rememberSaveable { mutableStateOf(false) }
  var openedJson by rememberSaveable { mutableStateOf<String?>(null) }
  var changeDraft by rememberSaveable(stateSaver = OtherAlarmDraftSaver) { mutableStateOf(OtherAlarmDraft()) }
  val opened = remember(openedJson) { MoreAlarms.decode(openedJson).firstOrNull() }

  fun change(turnedOff: Int?, edit: (List<MoreAlarms.Alarm>) -> List<MoreAlarms.Alarm>) {
    operations.run(SAVE_ERROR, unreadable = CANT_CHANGE, task = {
      MoreAlarms.edit(context, change = edit)
      turnedOff?.let { AlarmScheduler.cancelSnooze(context, it) }
      AlarmScheduler.rescheduleMore(context)
    }) {
      revision++
    }
  }

  fun openChange(alarm: MoreAlarms.Alarm) {
    // Reopened after the sheet was only hidden, the same alarm keeps what was typed.
    val kept = keptOpened(opened, alarm)
    if (kept == null) changeDraft = OtherAlarmDraft.of(alarm.config)
    openedJson = MoreAlarms.encode(listOf(kept ?: alarm))
    operations.error = null
    changing = true
  }

  EverydayPanel("Other alarms", modifier, fill = fill, scroll = fill) {
    val list = alarms.orEmpty()
    if (list.isEmpty()) {
      ToolsText(if (unread) "Your other alarms can’t be read right now; they may still ring. Restart the Portal first. " +
          "If that doesn’t help, remove them and add them again."
          else "Add one here, or ask Jarvis, e.g. “also wake me at 9 on Saturdays”.", secondary = true)
    }
    list.forEachIndexed { index, alarm ->
      if (index > 0) EverydayDivider()
      OtherAlarmRow(alarm, enabled = !operations.busy, use24 = use24,
          onChange = { openChange(alarm) },
          onToggle = {
            // Turned off by hand: a hidden Change sheet must not remember it as on.
            if (opened?.id == alarm.id) openedJson = null
            change(alarm.id.takeIf { alarm.config.enabled }) { all -> all.map { if (it.id == alarm.id) it.copy(config = it.config.copy(enabled = !it.config.enabled)) else it } }
          },
          onRemove = { removeId = alarm.id },
          skip = AlarmSkipChoice.of(facts, alarm),
          onSkip = { atMs -> operations.skipNext(context, alarm, atMs) },
          onUndoSkip = { operations.undoSkip(context, alarm.id) },
          refused = AlarmWords.refused(facts, alarm))
    }
    val full = alarms != null && list.size >= MoreAlarms.MAX
    EverydayActions {
      ToolsButton("Add alarm", primary = true, enabled = alarms != null && !full && !operations.busy) {
        operations.error = null
        adding = true
      }
      if (unread) ToolsButton("Remove them all", destructive = true, enabled = !operations.busy) { removingUnread = true }
    }
    if (full) ToolsText(FULL, secondary = true)
    EverydayError(operations.error.takeUnless { removeId != null || adding || changing })
  }

  if (adding) {
    OtherAlarmSheet("Add alarm", addDraft, use24, operations, onEdit = { edit -> addDraft = edit(addDraft) },
        onDismiss = { adding = false }, onCancel = { adding = false; addDraft = OtherAlarmDraft() }) {
      addDraft.config()?.let { config ->
        operations.run(SAVE_ERROR, task = {
          addOtherAlarm(context, config)
        }) { added ->
          revision++
          if (added) { adding = false; addDraft = OtherAlarmDraft() } else operations.error = UNREADABLE
        }
      }
    }
  }

  if (changing && opened != null) {
    fun close(forget: Boolean) {
      changing = false
      // That alarm is not there to change any more, so neither the message nor the draft is kept.
      val refused = operations.error == GONE || operations.error == DIFFERENT
      if (refused) operations.error = null
      if (refused || forget) openedJson = null
    }
    OtherAlarmSheet("Change alarm", changeDraft, use24, operations, onEdit = { edit -> changeDraft = edit(changeDraft) },
        onDismiss = { close(forget = false) }, onCancel = { close(forget = true) },
        note = changeNote(opened.config)) {
      changeDraft.changed(opened.config)?.let { config ->
        operations.run(SAVE_ERROR, unreadable = CANT_CHANGE, task = { saveChangedAlarm(context, opened, config) }) { result ->
          val refused = changeError(result)
          if (refused == null) close(forget = true)
          operations.error = refused
          revision++
        }
      }
    }
  }

  if (removingUnread) ToolsConfirm(
      "Remove your other alarms?",
      "They can’t be read, so they can’t be shown. None of them will ring. If you haven’t restarted the Portal yet, try that first.",
      confirmLabel = "Remove alarms",
      onDismiss = { removingUnread = false },
      onConfirm = {
        removingUnread = false
        operations.run("Couldn’t remove them. Restart the Portal and try again.", task = { removeUnreadableAlarms(context) }) { revision++ }
      },
  )

  removeId?.let { id ->
    val selected = alarms?.firstOrNull { it.id == id }
    ToolsConfirm(
        "Remove this alarm?",
        selected?.let { "Remove the ${clockText(it.config, use24)} alarm? Your other alarms stay on." } ?: GONE,
        confirmLabel = "Remove alarm",
        onDismiss = { removeId = null },
        onConfirm = { removeId = null; if (selected != null) change(id) { all -> all.filterNot { it.id == id } } },
    )
  }
}

/** The Add and Change alarm sheet, with an optional [note] on top; [onEdit] applies one edit to the current draft. */
@Composable
private fun OtherAlarmSheet(title: String, draft: OtherAlarmDraft, use24: Boolean, operations: EverydayOperations,
    onEdit: ((OtherAlarmDraft) -> OtherAlarmDraft) -> Unit, onDismiss: () -> Unit, onCancel: () -> Unit,
    note: String? = null, onSave: () -> Unit) {
  val enabled = !operations.busy
  EverydaySheet(title, onDismiss = { if (!operations.busy) onDismiss() }, actions = {
    ToolsButton("Cancel", enabled = enabled, onClick = onCancel)
    ToolsButton("Save", primary = true, enabled = enabled && draft.config() != null, onClick = onSave)
  }, aboveKeyboard = true) {
    if (note != null) {
      ToolsText(note, secondary = true)
      Spacer(Modifier.height(24.dp))
    }
    AlarmTimeFields(draft.typedHour, draft.minute, use24, enabled = enabled, fallbackHour = 7, fallbackMinute = 0,
        onHour = { edit -> onEdit { it.editHour(edit) } }, onMinute = { text -> onEdit { it.copy(minute = text) } })
    Spacer(Modifier.height(24.dp))
    ToolsText("Repeat: choose days, or leave all off for a one-time alarm.", secondary = true)
    Spacer(Modifier.height(12.dp))
    EverydayDayChips(draft.days, enabled = enabled) { day -> onEdit { it.toggled(day) } }
    Spacer(Modifier.height(24.dp))
    ToolsField("Label (optional)", draft.label, { text -> onEdit { it.copy(label = text.take(MAX_LABEL)) } }, enabled = enabled)
    EverydayError(operations.error)
  }
}

private fun clockText(c: AlarmConfig.Config, use24: Boolean) = AlarmWords.time(c.hour, c.minute, use24)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OtherAlarmRow(alarm: MoreAlarms.Alarm, enabled: Boolean, use24: Boolean, onChange: () -> Unit,
    onToggle: () -> Unit, onRemove: () -> Unit, skip: AlarmSkipChoice? = null, onSkip: (Long) -> Unit = {},
    onUndoSkip: () -> Unit = {}, refused: String? = null) {
  val c = alarm.config
  Column(Modifier.fillMaxWidth().heightIn(min = 100.dp).padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      if (otherAlarmTimeBeside(maxWidth.value, LocalDensity.current.fontScale)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
          OtherAlarmWords(c, refused != null, Modifier.weight(1f))
          EverydayValue(clockText(c, use24), size = 56)
        }
      } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          EverydayValue(clockText(c, use24), size = 56)
          OtherAlarmWords(c, refused != null, Modifier.fillMaxWidth())
        }
      }
    }
    refused?.let { ToolsText(it) }
    SkippedRing(skip, enabled = enabled, onUndo = onUndoSkip)
    // On one line where they fit. The turned Mini's right column is too narrow for three: Remove goes below.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
      ToolsButton("Change", enabled = enabled, onClick = onChange)
      ToolsButton(if (c.enabled) "Turn off" else "Turn on", enabled = enabled, onClick = onToggle)
      SkipNextButton(skip, enabled = enabled, onSkip = onSkip)
      ToolsButton("Remove", destructive = true, enabled = enabled, onClick = onRemove)
    }
  }
}

@Composable
private fun OtherAlarmWords(config: AlarmConfig.Config, refused: Boolean, modifier: Modifier) {
  Column(modifier) {
    EverydayTitle(otherAlarmSubtitle(config))
    ToolsStatus(when {
      !config.enabled -> "Alarm off"
      refused -> "Alarm needs attention"
      else -> "Alarm enabled"
    }, active = config.enabled && !refused)
  }
}

/** "10:45 PM" takes about 230 dp. In the turned Mini's column (322 dp) the days beside it would break inside a word. */
internal fun otherAlarmTimeBeside(widthDp: Float, fontScale: Float): Boolean = widthDp >= 400f * fontScale
