/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import java.text.BreakIterator
import java.util.Locale

/**
 * A Home dialog card. [actions] stay put below the scrolling [content]; without them everything scrolls together.
 * [onBackOrOutside] answers Back and a tap beside the card; the Close button always calls [onDismiss].
 * [atTop] moves the card to the top edge, out of the keyboard's way. Without [closeButton] the [actions] must offer a way out.
 */
@Composable
internal fun ApprovedHomeDialog(
    title: String,
    onDismiss: () -> Unit,
    onBackOrOutside: () -> Unit = onDismiss,
    atTop: Boolean = false,
    closeButton: Boolean = true,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
  if (!LocalApprovedLauncherPageActive.current || !LocalApprovedWidgetPageInput.current) return
  androidx.compose.ui.window.Dialog(onDismissRequest = onBackOrOutside,
      properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { ProvideHearthpaneTouchTargets {
    ReportHomeDialogTouches()
    HomeDialogPlace(atTop)
    CompositionLocalProvider(LocalApprovedHomePopup provides true) {
    // Compact (the Mini): the shared 24 dp side margin instead of 80%, so content gets 752 dp, not 640.
    val frame = if (currentLayoutClass().compact) compactDialogFrame(880, 1096)
        else Modifier.widthIn(max = 880.dp).fillMaxWidth(.8f).heightIn(max = 1096.dp)
    ApprovedHomeSurface(frame, radius = 28.dp) {
      if (actions == null) {
        Column(Modifier.padding(36.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
          HomeDialogHeader(title, onDismiss, closeButton)
          content()
        }
      } else {
        // The Mini turned: a slimmer edge, so the card is short enough to sit above the keyboard.
        Column(Modifier.padding(if (currentLayoutClass().compactLandscape) 24.dp else 36.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
          HomeDialogHeader(title, onDismiss, closeButton)
          Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
              verticalArrangement = Arrangement.spacedBy(18.dp), content = content)
          actions()
        }
      }
    }
    }
  }}
}

/** Where the dialog's window sits: in the middle, or just below the top edge. */
@Composable
internal fun HomeDialogPlace(atTop: Boolean) {
  val view = LocalView.current
  DisposableEffect(view, atTop) {
    (view.parent as? DialogWindowProvider)?.window?.let { window ->
      window.attributes = window.attributes.apply {
        gravity = if (atTop) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
        y = if (atTop) (16 * view.resources.displayMetrics.density).toInt() else 0
      }
    }
    onDispose { }
  }
}

@Composable
private fun HomeDialogHeader(title: String, onDismiss: () -> Unit, closeButton: Boolean) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(title, color = ApprovedHomePalette.Text, fontSize = 32.sp, lineHeight = 42.sp,
        fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    if (closeButton) ApprovedHomeTextButton("Close", onClick = onDismiss)
  }
}

/** The optional name of a custom timer: the cap and the default of Tools › Timers. */
internal object HomeTimerName {
  /** The text the field keeps: at most [DinnerWire.MAX_NAME] long, never ending in half an emoji. */
  fun typed(text: String): String {
    if (text.length <= DinnerWire.MAX_NAME) return text
    val characters = BreakIterator.getCharacterInstance().also { it.setText(text) }
    val end = if (characters.isBoundary(DinnerWire.MAX_NAME)) DinnerWire.MAX_NAME else characters.preceding(DinnerWire.MAX_NAME)
    return text.substring(0, end)
  }

  fun toStart(text: String): String = text.ifBlank { SharedTimer.DEFAULT_NAME }
}

/**
 * A custom timer: ±steppers (remote/touch friendly) and an optional name. Nothing here asks for focus,
 * so the keyboard only opens for somebody who goes to the name.
 *
 * A hidden status bar (`policy_control`) stops keyboard insets on Android 10: the window neither moves nor
 * shrinks for the keyboard. So the card goes to the top while the name is typed, and it has to be short: on the
 * Mini turned the name sits beside the minutes, about 325 dp in all.
 */
@Composable
internal fun CustomTimerDialog(onStart: (name: String, durationMs: Long) -> Unit, onDismiss: () -> Unit) {
  var name by remember { mutableStateOf("") }
  var minutes by remember { mutableStateOf(5) }
  var seconds by remember { mutableStateOf(0) }
  // Set while the name has focus: Back or a tap beside the card then only ends the typing.
  var endTyping by remember { mutableStateOf<(() -> Unit)?>(null) }
  ApprovedHomeDialog("Custom timer", onDismiss, onBackOrOutside = {
    val end = endTyping
    if (end != null) end() else onDismiss()
  }, atTop = endTyping != null, actions = {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
      TimerChip("Cancel") { onDismiss() }
      TimerChip("Start ${minutes}:%02d".format(seconds), enabled = minutes > 0 || seconds > 0) {
        onStart(HomeTimerName.toStart(name), (minutes * 60 + seconds) * 1000L)
      }
    }
  }) {
    val focus = LocalFocusManager.current
    val nameField: @Composable (Modifier) -> Unit = { modifier ->
      ToolsField("Name (optional)", name, { name = HomeTimerName.typed(it) }, modifier = modifier.onFocusChanged { state ->
        endTyping = if (state.hasFocus) ({ focus.clearFocus() }) else null
      })
    }
    val steppers: @Composable () -> Unit = {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        DurationStepper("min", minutes, digits = 3, step = 1, onHeld = { up, done ->
          HoldSteps.minutes(minutes, up, done)?.let { minutes = it } != null
        }) { minutes = (minutes + it).coerceIn(0, HoldSteps.MAX_MINUTES) }
        Text(":", color = ApprovedHomePalette.Text, fontSize = 48.sp, lineHeight = 60.sp)
        DurationStepper("sec", seconds, digits = 2, step = HoldSteps.SECOND_STEP, onHeld = { up, done ->
          HoldSteps.seconds(seconds, up, done)?.let { seconds = it } != null
        }) { seconds = (seconds + it + 60) % 60 }
      }
    }
    if (currentLayoutClass().compactLandscape) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        nameField(Modifier.weight(1f))
        steppers()
      }
    } else {
      nameField(Modifier)
      Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { steppers() }
    }
  }
}

/**
 * A tap changes [value] by [step]; [onHeld] is asked for each step while a button is held, false when there is none.
 * The number always has room for [digits], so the buttons don't move away under the finger at 100.
 */
@Composable
private fun DurationStepper(
    label: String, value: Int, digits: Int, step: Int, onHeld: (up: Boolean, done: Int) -> Boolean, onChange: (Int) -> Unit,
) {
  val number = LocalTextStyle.current.merge(TextStyle(fontSize = 48.sp, lineHeight = 60.sp, fontWeight = FontWeight.Normal,
      textAlign = TextAlign.Center))
  val measurer = rememberTextMeasurer()
  val widest = remember(measurer, number, digits) { measurer.measure("0".repeat(digits), number).size.width }
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(label.uppercase(Locale.getDefault()), color = ApprovedHomePalette.Secondary,
        fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.size(8.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      StepButton("−", onHeld = { onHeld(false, it) }) { onChange(-step) }
      Text("%02d".format(value), color = ApprovedHomePalette.Text, style = number, maxLines = 1,
          modifier = Modifier.widthIn(min = with(LocalDensity.current) { widest.toDp() }))
      StepButton("+", onHeld = { onHeld(true, it) }) { onChange(step) }
    }
  }
}

@Composable
private fun StepButton(label: String, onHeld: (done: Int) -> Boolean, onClick: () -> Unit) {
  Surface(
      color = ApprovedHomePalette.Chrome,
      shape = RoundedCornerShape(16.dp),
      modifier = Modifier.size(68.dp).repeatWhileHeld(onHeld).tvFocusable(RoundedCornerShape(16.dp)) { onClick() },
  ) {
    Box(contentAlignment = Alignment.Center) {
      Text(label, color = ApprovedHomePalette.Accent, fontSize = 26.sp, lineHeight = 35.sp)
    }
  }
}

@Composable
private fun TimerChip(label: String, enabled: Boolean = true, onClick: () -> Unit) {
  Surface(
      color = ApprovedHomePalette.Chrome,
      shape = RoundedCornerShape(16.dp),
      modifier = Modifier.heightIn(min = 52.dp)
          .tvFocusable(RoundedCornerShape(16.dp), enabled = enabled) { onClick() },
  ) {
    Text(
        label,
        color = if (enabled) ApprovedHomePalette.Accent else ApprovedHomePalette.Secondary,
        fontSize = 22.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
    )
  }
}

@Composable
internal fun ApprovedAppActions(
    app: AppEntry,
    assignments: Map<String, String>,
    favorite: Boolean,
    onLaunch: () -> Unit,
    onFavorite: () -> Unit,
    onFolder: (String) -> Unit,
    onUninstall: () -> Unit,
    onDismiss: () -> Unit,
) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var confirmUninstall by remember { mutableStateOf(false) }
  var editingFolder by remember { mutableStateOf(false) }
  var newFolder by remember { mutableStateOf("") }
  ApprovedHomeDialog(app.label, onDismiss) {
    if (confirmUninstall) {
      Text("Uninstall ${app.label}? Android will ask you to confirm.", color = ApprovedHomePalette.Secondary, fontSize = 23.sp)
      ApprovedHomeTextButton("Cancel") { confirmUninstall = false }
      ApprovedHomeTextButton("Uninstall", onClick = onUninstall)
    } else if (editingFolder) {
      Text("Move to folder", color = ApprovedHomePalette.Text, fontSize = 26.sp)
      (assignments.values + Curation.folders.values).filter { it.isNotBlank() }.distinct().sorted().forEach { name ->
        ApprovedHomeTextButton(name, Modifier.fillMaxWidth()) { onFolder(name) }
      }
      androidx.compose.material3.OutlinedTextField(newFolder, { newFolder = it }, singleLine = true,
          placeholder = { Text("New folder name") }, modifier = Modifier.fillMaxWidth())
      ApprovedHomeTextButton("Create folder", enabled = newFolder.isNotBlank()) { onFolder(newFolder.trim()) }
      ApprovedHomeTextButton("Remove from folder") { onFolder("") }
    } else {
      ApprovedHomeTextButton("Open", onClick = onLaunch)
      ApprovedHomeTextButton(if (favorite) "Remove from favorites" else "Add to favorites", onClick = onFavorite)
      ApprovedHomeTextButton("Move to folder") { editingFolder = true }
      if (app.component.packageName != context.packageName) {
        ApprovedHomeTextButton("App info") {
          runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
              Uri.parse("package:${app.component.packageName}"))) }; onDismiss()
        }
        ApprovedHomeTextButton("Close app") {
          runCatching { (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
              .killBackgroundProcesses(app.component.packageName) }; onDismiss()
        }
      }
      if (app.uninstallable) ApprovedHomeTextButton("Uninstall") { confirmUninstall = true }
    }
  }
}
