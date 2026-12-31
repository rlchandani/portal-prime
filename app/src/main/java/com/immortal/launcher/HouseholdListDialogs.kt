/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.settings.HouseholdListSettings
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import org.json.JSONObject

/** Item details, Clear done confirmation and the one-time migration dialog. */
@Composable
internal fun HouseholdListDialogs(dialog: ListDialog, view: HouseholdListView, toast: HouseholdListToast, place: HouseholdListPlace,
                                  onDismiss: () -> Unit) {
  val context = LocalContext.current
  DialogFrame(onDismiss) {
    when (dialog) {
      is ListDialog.Item -> ItemDetails(dialog.id, view, toast, place, onDismiss)
      ListDialog.ClearDone -> {
        val n = view.list.done().size
        DialogTitle(if (n == 1) "Clear 1 done item?" else "Clear $n done items?")
        DialogBody("They’re removed from the other Portals and everyone’s phone too. You can undo for a few seconds.")
        DialogActions {
          ApprovedHomeTextButton("Cancel", onClick = onDismiss)
          ApprovedHomePillButton("Clear done") {
            context.runListCommand(toast) { c, s, now -> c.clearDone(s, now) }
            onDismiss()
          }
        }
      }
      is ListDialog.Migration -> {
        DialogTitle(dialog.summary.title)
        DialogBody(dialog.summary.body)
        DialogActions { ApprovedHomePillButton("Show the list", onClick = onDismiss) }
      }
    }
  }
}

/**
 * The name "Done" still has to save, or null when there is none: nothing typed, only spaces, or still the name renaming
 * began with ([before]). Someone else may have renamed the item meanwhile; an untouched field must not undo that.
 */
internal fun renameOnDone(before: String?, typed: String?): String? =
    HouseholdListText.clean(typed)?.takeIf { it != HouseholdListText.clean(before) }

/** The new name with its cursor: at the end when the field is built (also after a turn), from then on where the finger puts it. */
@Composable
internal fun rememberNewNameField(name: String): MutableState<TextFieldValue> =
    remember { mutableStateOf(TextFieldValue(name, TextRange(name.length))) }

/** What was typed, cut to what the list takes; the cursor stays where it is. */
internal fun newNameTyped(field: TextFieldValue): TextFieldValue =
    if (field.text.length <= HouseholdListText.MAX_TEXT) field else field.copy(text = field.text.take(HouseholdListText.MAX_TEXT))

@Composable
private fun NewNameField(name: String, onType: (String) -> Unit, onDone: () -> Unit, modifier: Modifier) {
  val palette = LocalApprovedPalette.current
  var field by rememberNewNameField(name)
  BasicTextField(field, { field = newNameTyped(it); onType(field.text) }, singleLine = true,
      textStyle = TextStyle(color = palette.text, fontSize = 32.sp), cursorBrush = SolidColor(palette.accent),
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { onDone() }), modifier = modifier)
}

@Composable
private fun ItemDetails(id: String, view: HouseholdListView, toast: HouseholdListToast, place: HouseholdListPlace,
                        onDismiss: () -> Unit) {
  val context = LocalContext.current
  val palette = LocalApprovedPalette.current
  val item = view.list.items[id]?.takeIf { it.alive }
  if (item == null) {
    DialogTitle("This item was removed")
    DialogBody("Someone removed it on another device a moment ago.")
    DialogActions { ApprovedHomePillButton("OK", onClick = onDismiss) }
    return
  }
  val focus = remember { FocusRequester() }
  val draft = place.newName
  if (draft != null) {
    Row(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(48.dp)).background(palette.surface2)
        .padding(start = 32.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      NewNameField(draft, onType = place::type, onDone = {
        context.runListCommand(toast) { c, s, now -> c.rename(s, id, draft, now) }; place.stopRenaming()
      }, modifier = Modifier.weight(1f).focusRequester(focus))
      ApprovedHomePillButton("Save") {
        context.runListCommand(toast) { c, s, now -> c.rename(s, id, draft, now) }; place.stopRenaming()
      }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
  } else DialogTitle(item.text.value)
  Spacer(Modifier.height(12.dp))
  DialogBody("Added by ${item.added.by}, ${HouseholdListTime.long(item.added.at, view.now, view.use24)}")
  if (item.text.stamp.at > item.added.at) DialogBody("Renamed by ${item.text.stamp.by}, ${HouseholdListTime.long(item.text.stamp.at, view.now, view.use24)}")
  if (item.done.value) DialogBody("Ticked by ${item.done.stamp.by}, ${HouseholdListTime.long(item.done.stamp.at, view.now, view.use24)}")
  HouseholdListNotes.note(item)?.let { note ->
    Column(Modifier.fillMaxWidth().padding(top = 20.dp).clip(RoundedCornerShape(20.dp)).background(palette.surface2).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
      Text(note.text, color = palette.text, fontSize = 22.sp, lineHeight = 30.sp)
      if (note.kind == HouseholdListNotes.Kind.EDITED) {
        ApprovedHomePillButton("Use “${note.alt}” instead") { context.runListCommand(toast) { c, s, now -> c.useAlt(s, id, now) } }
        ApprovedHomeTextButton("Keep “${item.text.value}”") { context.runListCommand(toast) { c, s, now -> c.keepName(s, id, now) } }
      } else {
        ApprovedHomeTextButton("OK") { context.runListCommand(toast) { c, s, now -> c.acknowledgeKept(s, id, now) } }
      }
    }
  }
  DialogActions {
    if (draft == null) ApprovedHomeTextButton("Rename") { place.startRenaming(item.text.value) }
    else ApprovedHomeTextButton("Cancel") { place.stopRenaming() }
    if (!item.done.value) ApprovedHomeTextButton("Move to top") { context.runListCommand(toast) { c, s, now -> c.moveToTop(s, id, now) } }
    ApprovedHomeTextButton("Remove") { context.runListCommand(toast) { c, s, now -> c.remove(s, id, now) }; onDismiss() }
    Spacer(Modifier.weight(1f))
    ApprovedHomePillButton("Done") {
      renameOnDone(place.nameBefore, place.newName)?.let { name -> context.runListCommand(toast) { c, s, now -> c.rename(s, id, name, now) } }
      onDismiss()
    }
  }
}

@Composable
private fun DialogFrame(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
  val palette = LocalApprovedPalette.current
  val compact = currentLayoutClass().compact
  Box(Modifier.fillMaxSize().background(Color(0x66000000)).dismissScrim(onDismiss = onDismiss),
      contentAlignment = Alignment.Center) {
    // Compact: nearly full width (60% of 800 dp is too narrow) and scrolling on the short landscape window.
    val frame = if (compact) {
      Modifier.padding(horizontal = 24.dp, vertical = 32.dp).fillMaxWidth().widthIn(max = 980.dp)
          .clip(RoundedCornerShape(32.dp)).background(palette.surface)
          .blockScrimTaps().verticalScroll(rememberScrollState()).padding(32.dp)
    } else {
      Modifier.widthIn(max = 980.dp).fillMaxWidth(0.6f).clip(RoundedCornerShape(32.dp)).background(palette.surface)
          .blockScrimTaps().padding(40.dp)
    }
    Column(frame, content = content)
  }
}

@Composable private fun DialogTitle(text: String) =
    Text(text, color = LocalApprovedPalette.current.text, fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.SemiBold)

@Composable private fun DialogBody(text: String) =
    Text(text, color = LocalApprovedPalette.current.secondary, fontSize = 22.sp, lineHeight = 30.sp, modifier = Modifier.padding(top = 8.dp))

@Composable private fun DialogActions(content: @Composable RowScope.() -> Unit) {
  if (currentLayoutClass().compact) {
    CompactDialogActions(content)
  } else {
    Row(Modifier.fillMaxWidth().padding(top = 32.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
  }
}

/** Compact: the action buttons wrap to another line rather than squeeze a label. */
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun CompactDialogActions(content: @Composable RowScope.() -> Unit) {
  FlowRow(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}

/** "Household list settings": the registry-driven rows for this Portal's display options. */
@Composable
internal fun HouseholdListSettingsPanel(view: HouseholdListView, onBack: () -> Unit, onClose: () -> Unit) {
  val context = LocalContext.current
  val palette = LocalApprovedPalette.current
  var snapshot by remember { mutableStateOf(HouseholdListConfig.load(context)) }
  Row(Modifier.fillMaxWidth().height(76.dp), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    RoundIconButton("back", "Back", onBack)
    Text("Household list settings", color = palette.text, fontSize = 40.sp, lineHeight = 48.sp,
        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    RoundIconButton("x", "Close", onClose)
  }
  Spacer(Modifier.height(24.dp))
  // Compact: the rows scroll inside the shorter sheet.
  val rowsFrame = if (currentLayoutClass().compact) Modifier.verticalScroll(rememberScrollState()) else Modifier
  Column(Modifier.widthIn(max = 1000.dp).then(rowsFrame)) {
    SettingsRows(HouseholdListSettings.domain, snapshot) { key, value ->
      HouseholdListSettings.domain.apply(context, JSONObject().put(key, value))
      snapshot = HouseholdListConfig.load(context)
    }
    Spacer(Modifier.height(24.dp))
    Text("The list is the same everywhere. These display settings are for this Portal only. ${view.status.long}.",
        color = palette.secondary, fontSize = 22.sp, lineHeight = 30.sp)
  }
}
