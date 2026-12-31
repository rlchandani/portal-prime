/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Add or edit a reminder on the Portal: what, who it's for (an enrolled person or the household),
 * an optional day and time, and Private (on by default for adults and teens; never for kids or
 * the household). [existing] null adds; [forPerson] preselects the owner. A personal Home gives a [cover].
 */
@Composable
internal fun ReminderEditSheet(existing: Reminder?, forPerson: WhosTherePerson?, people: List<WhosTherePerson>,
                               cover: ReminderSheetCover? = null, onDismiss: () -> Unit) {
  key(existing?.id) { ReminderSheetContent(existing, forPerson, people, cover, onDismiss) }
}

/**
 * What hides the sheet from others: [why], whether the owner may tap Show, and whether it [hides] a draft whose Private
 * switch is on or off.
 */
internal class ReminderSheetCover(val why: String, val canReveal: Boolean, val hides: (draftPrivate: Boolean) -> Boolean)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderSheetContent(current: Reminder?, forPerson: WhosTherePerson?, people: List<WhosTherePerson>,
                                 cover: ReminderSheetCover?, onDismiss: () -> Unit) {
  // As it was when the sheet opened: what the person changed is told by comparing with this.
  val existing = remember { current }
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  val use24 = remember { ImmortalSettings.use24HourClock(context) }
  // Not saved with the screen: when Home is recreated the sheet closes, and a surviving form would open with the next
  // reminder, or with a new one.
  var form by remember {
    mutableStateOf(ReminderSheetForm.open(existing, forPerson, ReminderStore.clock(), TimeZone.getDefault(), use24))
  }
  LaunchedEffect(Unit) {
    if (withContext(Dispatchers.IO) { ReminderAnyDayConfig.load(context).enabled }) form = form.copy(anyDay = true)
  }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  fun save() {
    val draft = when (val save = form.save(existing, people, ReminderStore.clock(), TimeZone.getDefault())) {
      is ReminderSheetForm.Save.Problem -> { error = save.message; return }
      is ReminderSheetForm.Save.Ready -> save.draft
    }
    busy = true
    error = null
    scope.launch {
      val r = withContext(Dispatchers.IO) {
        runCatching {
          if (existing == null) RemindersFeature.add(context, draft, RemindersFeature.creator(context, forPerson))
          else RemindersFeature.edit(context, existing, draft)
        }.getOrElse { ReminderResult.Refused("failed") }
      }
      busy = false
      when (r) {
        is ReminderResult.Ok -> onDismiss()
        is ReminderResult.Refused -> error = ReminderSheetForm.refusal(r.code)
      }
    }
  }

  // Covered, the form isn't drawn at all: nothing to read, also not for a screen reader. The draft stays in [form].
  val covering = cover?.takeIf { it.hides(form.private) }
  ToolsSheet(if (existing == null) "New reminder" else "Edit reminder", { if (!busy) onDismiss() }, actions = {
    // In the fixed footer: the fields scroll, and their end can be out of sight when something didn't work.
    Column(Modifier.fillMaxWidth()) {
      if (covering == null && error != null) {
        EverydayError(error)
        Spacer(Modifier.height(16.dp))
      }
      FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
          verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (covering != null) {
          ToolsButton("Close", enabled = !busy) { onDismiss() }
          if (covering.canReveal) ToolsButton("Show", primary = true) { WhosThere.reveal() }
        } else {
          if (existing != null) ToolsButton("Delete", destructive = true, enabled = !busy) {
            busy = true
            error = null
            scope.launch {
              val r = withContext(Dispatchers.IO) {
                ReminderSheetForm.attempt("deleted") { RemindersFeature.delete(context, existing.id) }
              }
              busy = false
              val problem = ReminderSheetForm.deleteProblem(r)
              if (problem == null) onDismiss() else error = problem
            }
          }
          ToolsButton("Cancel", enabled = !busy) { onDismiss() }
          ToolsButton(if (existing == null) "Add reminder" else "Save", primary = true, enabled = !busy) { save() }
        }
      }
    }
  }) {
    if (covering != null) CoveredReminder(covering.why)
    else ReminderFields(form, existing, people, use24, enabled = !busy) {
      form = it
      error = null // Answered by the change; the keyboard leaves little room for both.
    }
  }
}

@Composable
private fun CoveredReminder(why: String) {
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(keyboard) { keyboard?.hide() }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    WhosThereGlyph(WtGlyph.LOCK, LocalApprovedPalette.current.secondary)
    ToolsText(why, secondary = true)
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReminderFields(form: ReminderSheetForm, existing: Reminder?, people: List<WhosTherePerson>, use24: Boolean,
                           enabled: Boolean, onChange: (ReminderSheetForm) -> Unit) {
  val owner = form.owner(existing, people)
  ToolsField("What to remember", form.title, { onChange(form.copy(title = it.take(ReminderLimits.TITLE_MAX * 2))) }, enabled = enabled)
  ToolsChoice("For", form.ownerLabel(existing, people), form.ownerOptions(existing, people)) {
    onChange(form.withOwner(it, existing, people))
  }
  val timeInView = remember { BringIntoViewRequester() }
  var daysChosen by remember { mutableStateOf(0) }
  LaunchedEffect(daysChosen) {
    if (daysChosen == 0) return@LaunchedEffect
    withFrameNanos { } // the field is placed first
    timeInView.bringIntoView()
  }
  fun choose(next: ReminderSheetForm) {
    if (form.asksForTime(next)) daysChosen++
    onChange(next)
  }
  // In here, so a cover takes the month away with the fields. The form is the sheet's own and stays.
  var month by remember { mutableStateOf(false) }
  ToolsChoice("When", form.dayLabel(), form.dayChoices()) {
    if (it == ReminderSheetForm.ANOTHER_DAY) month = true else choose(form.withDay(it))
  }
  if (month) ReminderDayPage(form.chosenDay, onDismiss = { month = false }) { day, today ->
    choose(form.withPicked(day, today))
    month = false
  }
  if (form.dayOffset != null) ToolsField("Time (blank for ${ReminderDue.defaultTime(use24)})", form.time,
      { onChange(form.copy(time = it.take(12))) }, modifier = Modifier.bringIntoViewRequester(timeInView), enabled = enabled)
  if (form.mayBePrivate(existing, people))
    PrivateRow(form.private, form.ownerLabel(existing, people)) { onChange(form.copy(private = it)) }
  else if (owner != null) ToolsText("${owner.name}’s reminders are never private. Parents can see everything.", secondary = true)
}

@Composable
private fun PrivateRow(checked: Boolean, name: String, onChange: (Boolean) -> Unit) {
  val p = LocalApprovedPalette.current
  Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Checkbox(checked = checked, onCheckedChange = null,
        colors = CheckboxDefaults.colors(checkedColor = p.accent, checkmarkColor = if (p.dark) p.background else Color.White,
            uncheckedColor = p.secondary), modifier = Modifier.size(68.dp))
    ToolsText("Private: only on $name’s Home, while they’re alone")
  }
}
