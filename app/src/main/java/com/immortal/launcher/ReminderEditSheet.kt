/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val HOME_LABEL = "Home (everyone)"

/**
 * Add or edit a reminder on the Portal: what, who it's for (an enrolled person or the household),
 * an optional day and time, and Private (on by default for adults and teens; never for kids or
 * the household). [existing] null adds; [forPerson] preselects the owner.
 */
@Composable
internal fun ReminderEditSheet(existing: Reminder?, forPerson: WhosTherePerson?, people: List<WhosTherePerson>,
                               onDismiss: () -> Unit) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  val use24 = remember { ImmortalSettings.use24HourClock(context) }
  var form by rememberSaveable(stateSaver = ReminderSheetForm.Saver) {
    mutableStateOf(ReminderSheetForm.open(existing, forPerson, people, ReminderStore.clock(), TimeZone.getDefault(), use24))
  }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  val owner = people.firstOrNull { it.id == form.ownerId }
  // An owner that lives only on another Portal keeps its id and name when edited here.
  val keepRemoteOwner = existing != null && existing.person != null && ReminderVisibility.ownerOf(existing, people) == null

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
          else RemindersFeature.edit(context, existing.id, draft)
        }.getOrElse { ReminderResult.Refused("failed") }
      }
      busy = false
      if (r is ReminderResult.Ok) onDismiss() else error = "Couldn’t save the reminder. Try again."
    }
  }

  ToolsSheet(if (existing == null) "New reminder" else "Edit reminder", { if (!busy) onDismiss() }, actions = {
    if (existing != null) ToolsButton("Delete", destructive = true, enabled = !busy) {
      busy = true
      scope.launch {
        withContext(Dispatchers.IO) { runCatching { RemindersFeature.delete(context, existing.id) } }
        busy = false
        onDismiss()
      }
    }
    ToolsButton("Cancel", enabled = !busy) { onDismiss() }
    ToolsButton(if (existing == null) "Add reminder" else "Save", primary = true, enabled = !busy) { save() }
  }) {
    ToolsField("What to remember", form.title, { form = form.copy(title = it.take(ReminderLimits.TITLE_MAX * 2)) }, enabled = !busy)
    val names = listOf(HOME_LABEL) + people.map { it.name } +
        listOfNotNull(existing?.personName?.takeIf { keepRemoteOwner && it.isNotBlank() })
    val current = owner?.name ?: if (keepRemoteOwner && form.ownerId == existing?.person) existing?.personName.orEmpty() else HOME_LABEL
    ToolsChoice("For", current, names) { picked ->
      val next = people.firstOrNull { it.name == picked }
      form = form.copy(
          ownerId = when {
            next != null -> next.id
            keepRemoteOwner && picked == existing?.personName -> existing.person
            else -> null
          },
          private = if (next != null) ReminderVisibility.defaultPrivate(next)
              else keepRemoteOwner && picked == existing?.personName && form.private)
    }
    ToolsChoice("When", form.dayLabel(), form.dayOptions().map { it.first }) { form = form.withDay(it) }
    if (form.dayOffset != null) ToolsField("Time (blank for ${ReminderDue.defaultTime(use24)})", form.time,
        { form = form.copy(time = it.take(12)) }, enabled = !busy)
    val privateAllowed = ReminderVisibility.canBePrivate(owner) || (keepRemoteOwner && form.ownerId == existing?.person)
    if (privateAllowed) PrivateRow(form.private, owner?.name ?: existing?.personName.orEmpty()) { form = form.copy(private = it) }
    else if (owner != null) ToolsText("${owner.name}’s reminders are never private. Parents can see everything.", secondary = true)
    EverydayError(error)
  }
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
