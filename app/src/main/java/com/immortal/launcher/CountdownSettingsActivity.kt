/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResumeAfterFirstComposition
import com.immortal.launcher.ui.theme.PortalPrimeTheme

import java.util.Calendar

class CountdownSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PortalPrimeTheme(darkTheme = false) { CountdownSettingsScreen() } }
    }
}

private val EMOJI_PALETTE = listOf("📅", "🎂", "🎉", "✈️", "❤️", "🎄", "🏖️", "🎓", "💍", "🍼", "⭐", "🏠")

@Composable
private fun CountdownSettingsScreen() {
    val onBack = rememberApprovedSettingsBack()
    SettingsScaffold(title = "Countdowns", onBack = onBack) { CountdownSettingsContent() }
}

@Composable
internal fun CountdownSettingsContent() {
    val context = LocalContext.current
    val onBack = rememberApprovedSettingsBack()
    var events by remember { mutableStateOf(CountdownConfig.loadSorted(context)) }
    // Tools may have changed the list, from another page of this Activity or from its own.
    val pageActive = LocalApprovedLauncherPageActive.current
    LaunchedEffect(pageActive) { if (pageActive) events = CountdownConfig.loadSorted(context) }
    OnResumeAfterFirstComposition { events = CountdownConfig.loadSorted(context) }
    val initialDate = remember { Calendar.getInstance() }
    var addDraft by rememberSaveable(stateSaver = CountdownDraftSaver) { mutableStateOf(CountdownDraft.blank(initialDate)) }
    var addError by remember { mutableStateOf<String?>(null) }
    // Change has its own draft, so nothing typed there turns up in Add. The countdown is kept as it was when opened.
    var changing by rememberSaveable { mutableStateOf(false) }
    var opened by rememberSaveable(stateSaver = OpenedCountdownSaver) { mutableStateOf<CountdownConfig.Event?>(null) }
    var changeDraft by rememberSaveable(stateSaver = CountdownDraftSaver) { mutableStateOf(CountdownDraft.blank(initialDate)) }
    var changeError by remember { mutableStateOf<String?>(null) }
    var removal by remember { mutableStateOf<CountdownConfig.Event?>(null) }
    var iconPicker by remember { mutableStateOf<CountdownForm?>(null) }
    fun openChange(event: CountdownConfig.Event) {
        // Reopened after the dialog was only closed, the same countdown keeps what was typed.
        if (event != opened) {
            opened = event
            changeDraft = CountdownDraft.of(event)
        }
        changeError = null
        changing = true
    }
    Column {
        ApprovedEditorsCollection("Your countdowns", events, key = { it.id }) { event ->
            ApprovedEditorsCollectionRow("${event.emoji}  ${event.label}",
                "${CountdownText.date(event.month, event.day, event.year)} · ${event.phrase()}",
                onRemove = { removal = event }, action = "Change", onAction = { openChange(event) })
        }
        ApprovedEditorsForm(actions = {
            ApprovedEditorsActions(error = addError, onCancel = {
                addDraft = CountdownDraft.blank(initialDate); addError = null; onBack()
            }) {
                addError = saveSettingsCountdown(context, addDraft)
                if (addError == null) {
                    addDraft = addDraft.copy(name = "")
                    events = CountdownConfig.loadSorted(context)
                }
            }
        }) {
            CountdownFields(addDraft, onIcon = { iconPicker = CountdownForm.ADD }) { edit -> addDraft = edit(addDraft); addError = null }
        }
    }
    opened?.takeIf { changing }?.let { original ->
        ApprovedSettingsDialog("Change countdown", onDismiss = { changing = false }, actions = {
            ApprovedEditorsActions("Save", error = changeError, onCancel = { changing = false; opened = null }) {
                changeError = saveSettingsCountdown(context, changeDraft, original)
                events = CountdownConfig.loadSorted(context)
                if (changeError == null) { changing = false; opened = null }
            }
        }) {
            CountdownFields(changeDraft, onIcon = { iconPicker = CountdownForm.CHANGE }) { edit ->
                changeDraft = edit(changeDraft); changeError = null
            }
        }
    }
    removal?.let { event ->
        ApprovedEditorsRemoveDialog(event.label, onCancel = { removal = null }) {
            addError = CountdownConfig.remove(context, event.id).message; removal = null
            events = CountdownConfig.loadSorted(context)
        }
    }
    iconPicker?.let { form ->
        val selected = if (form == CountdownForm.ADD) addDraft.emoji else changeDraft.emoji
        ApprovedSettingsDialog("Icon", onDismiss = { iconPicker = null }) {
            EMOJI_PALETTE.chunked(6).forEach { icons ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    icons.forEach { icon ->
                        ApprovedEditorsButton(if (icon == selected) "$icon ✓" else icon) {
                            if (form == CountdownForm.ADD) addDraft = addDraft.copy(emoji = icon)
                            else changeDraft = changeDraft.copy(emoji = icon)
                            iconPicker = null
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            ApprovedEditorsButton("Cancel") { iconPicker = null }
        }
    }
}

private enum class CountdownForm { ADD, CHANGE }

/** Saves the Add form, or the Change form of the countdown that was [opened]. Returns the message to show, or null when saved. */
internal fun saveSettingsCountdown(
    context: Context, draft: CountdownDraft, opened: CountdownConfig.Event? = null,
): String? {
    draft.error(opened, tidyName = false)?.let { return it }
    val wanted = checkNotNull(draft.event(opened, tidyName = false)) { "a draft without an error is a countdown" }
    return saveCountdown(context, wanted, opened).message
}

/** The fields of the Add form and of the Change dialog; [onEdit] applies one edit to the current draft. */
@Composable
private fun CountdownFields(
    draft: CountdownDraft, onIcon: () -> Unit, onEdit: ((CountdownDraft) -> CountdownDraft) -> Unit,
) {
    ApprovedEditorsField("Name", draft.name, { text -> onEdit { it.copy(name = text) } })
    Divider()
    if (!draft.yearly) {
        ApprovedEditorsNumber("Year", draft.year.toIntOrNull() ?: 2000, 2000, 2100, { year -> onEdit { it.withYear(year.toString()) } })
        Divider()
    }
    ApprovedEditorsNumber("Month", draft.month.toIntOrNull() ?: 1, 1, 12, { month -> onEdit { it.dated(month = month.toString(), today = Calendar.getInstance()) } }, wrap = true)
    Divider()
    ApprovedEditorsNumber("Day", draft.day.toIntOrNull() ?: 1, 1, 31, { day -> onEdit { it.dated(day = day.toString(), today = Calendar.getInstance()) } }, wrap = true)
    draft.nextIfOver(Calendar.getInstance())?.let { next ->
        Column(Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, bottom = 24.dp)) {
            Text(CountdownText.OVER, color = IosSecondary, fontSize = 23.sp, lineHeight = 34.sp)
            Spacer(Modifier.height(14.dp))
            ApprovedEditorsButton(CountdownText.use(next)) { onEdit { it.nextIfOver(Calendar.getInstance()) ?: it } }
        }
    }
    Divider()
    NavRow("Icon", value = draft.emoji, onClick = onIcon)
    Divider()
    ToggleRow("Repeats every year", draft.yearly, onChange = { yearly -> onEdit { it.repeating(yearly, Calendar.getInstance()) } })
}
