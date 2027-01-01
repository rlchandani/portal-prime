/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.immortal.launcher.ui.theme.PortalPrimeTheme

class TodoSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PortalPrimeTheme(darkTheme = false) { TodoSettingsScreen() } }
    }
}

@Composable
private fun TodoSettingsScreen() {
    val onBack = rememberApprovedSettingsBack()
    SettingsScaffold(title = "To-do", onBack = onBack) { TodoSettingsContent() }
}

/** The household list itself, as Home, Tools, Jarvis, the phones and the other Portals show it. */
@Composable
internal fun TodoSettingsContent() {
    val context = LocalContext.current
    val onBack = rememberApprovedSettingsBack()
    val state by remember(context) {
        HouseholdListStore.ensureLoaded(context)
        HouseholdListStore.state
    }.collectAsState()
    var draft by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var removal by remember { mutableStateOf<HouseholdItem?>(null) }
    var clearCompleted by remember { mutableStateOf(false) }
    val done = remember(state) { state.done() }
    val ordered = remember(state) { state.open() + state.done() }
    fun edit(op: (HouseholdListState, String, Long) -> HouseholdListOps.Result): HouseholdListOps.Outcome {
        val by = HouseholdListSync.selfName(context)
        return HouseholdListStore.edit(context) { op(it, by, HouseholdListStore.clock()) }
    }

    Column {
        ApprovedEditorsCollection("Household list", ordered, key = { it.id }) { item ->
            val ticked = item.done.value
            ApprovedEditorsCollectionRow(item.text.value,
                detail = if (ticked) "Completed" else "",
                onRemove = { error = null; removal = item },
                action = if (ticked) "Undo" else "Complete",
                onAction = { edit { s, by, at -> HouseholdListOps.setDone(s, item.id, !ticked, by, at, local = true) } })
        }
        ApprovedEditorsForm(actions = {
            ApprovedEditorsActions(error = error, enabled = true, onCancel = {
                draft = ""; error = null; onBack()
            }) {
                error = todoAddError(draft)
                    ?: todoAddError(edit { s, by, at -> HouseholdListOps.add(s, draft, by, at, local = true) },
                        HouseholdListStore.state.value, draft)
                if (error == null) draft = ""
            }
        }) {
            ApprovedEditorsField("What needs doing?", draft, { draft = it; error = null }, enabled = true)
        }
        if (done.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            ApprovedSettingsTextButton("Clear completed") { error = null; clearCompleted = true }
        }
    }
    removal?.let { item ->
        TodoRemoveDialog(item.text.value, error, onCancel = { removal = null; error = null }) {
            edit { s, by, at -> HouseholdListOps.remove(s, item.id, by, at, local = true) }
            removal = null
        }
    }
    if (clearCompleted) {
        TodoRemoveDialog("completed items", error,
            onCancel = { clearCompleted = false; error = null }) {
            edit { s, by, at -> HouseholdListOps.clearDone(s, done.map { it.id }, by, at, local = true) }
            clearCompleted = false
        }
    }
}

/** Why [draft] can't be added, or null. Pure. */
internal fun todoAddError(draft: String): String? = when {
    draft.isBlank() -> "Enter what needs doing."
    draft.trim().length > HouseholdListText.MAX_TEXT -> "Keep it to ${HouseholdListText.MAX_TEXT} characters."
    else -> null
}

internal fun todoAddError(outcome: HouseholdListOps.Outcome, list: HouseholdListState, draft: String): String? = when (outcome) {
    is HouseholdListOps.Outcome.Duplicate -> "That's already on the list."
    is HouseholdListOps.Outcome.Applied, is HouseholdListOps.Outcome.MovedBack -> null
    HouseholdListOps.Outcome.Full -> HouseholdListFull.text(list, listOf(draft), clearDone = "“Clear completed”")
    else -> "It couldn't be added. Try again."
}

@Composable
private fun TodoRemoveDialog(
    name: String, error: String?, onCancel: () -> Unit, onRemove: () -> Unit,
) {
    ApprovedSettingsDialog("Remove $name?", onDismiss = onCancel, help = error) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            ApprovedEditorsButton("Cancel", onClick = onCancel)
            SettingsRemoveButton(onClick = onRemove)
        }
    }
}
