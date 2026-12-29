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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.BreakIterator
import java.util.Locale

/**
 * A Home dialog card. With [actions] (a dialog somebody types in) those buttons stay put below the scrolling
 * [content] and the whole card moves above the keyboard; without, everything scrolls together.
 */
@Composable
internal fun ApprovedHomeDialog(
    title: String,
    onDismiss: () -> Unit,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
  if (!LocalApprovedLauncherPageActive.current || !LocalApprovedWidgetPageInput.current) return
  // A window that fits the system bars only pans for the keyboard, which can cover the buttons. One that
  // does not is told the keyboard's height, on every Android version.
  androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss,
      properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false,
          decorFitsSystemWindows = actions == null)) { ProvideHearthpaneTouchTargets {
    ReportHomeDialogTouches()
    CompositionLocalProvider(LocalApprovedHomePopup provides true) {
    // Compact (the Mini): the shared 24 dp side margin instead of 80%, so content gets 752 dp, not 640.
    val frame = if (currentLayoutClass().compact) compactDialogFrame(880, 1096)
        else Modifier.widthIn(max = 880.dp).fillMaxWidth(.8f).heightIn(max = 1096.dp)
    if (actions != null) HomeDialogAboveKeyboard(title, frame, onDismiss, actions, content)
    else ApprovedHomeSurface(frame, radius = 28.dp) {
      Column(Modifier.padding(36.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        HomeDialogHeader(title, onDismiss)
        content()
      }
    }
    }
  }}
}

@Composable
private fun HomeDialogHeader(title: String, onDismiss: () -> Unit) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(title, color = ApprovedHomePalette.Text, fontSize = 32.sp, lineHeight = 42.sp,
        fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    ApprovedHomeTextButton("Close", onClick = onDismiss)
  }
}

/** The card centred in what the keyboard leaves free. This window fills the screen, so a tap beside the card closes it here. */
@Composable
private fun HomeDialogAboveKeyboard(
    title: String,
    frame: Modifier,
    onDismiss: () -> Unit,
    actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
  val dismiss by rememberUpdatedState(onDismiss)
  BoxWithConstraints(
      Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { dismiss() } }.systemBarsPadding().imePadding(),
      contentAlignment = Alignment.Center,
  ) {
    val fit = HomeDialogFit.of(maxHeight.value.toInt())
    ApprovedHomeSurface(Modifier.padding(vertical = fit.marginDp.dp).then(frame)
        .pointerInput(Unit) { detectTapGestures { } }, radius = 28.dp) {
      Column(Modifier.padding(fit.paddingDp.dp), verticalArrangement = Arrangement.spacedBy(fit.gapDp.dp)) {
        if (fit.header) HomeDialogHeader(title, onDismiss)
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(18.dp), content = content)
        actions()
      }
    }
  }
}

/** Pure sizing of a typing dialog in the height the keyboard leaves (unit tested). */
internal data class HomeDialogFit(val marginDp: Int, val paddingDp: Int, val gapDp: Int, val header: Boolean) {
  /** What is left for the scrolling part when the window is [heightDp] tall. */
  fun bodyRoom(heightDp: Int): Int =
      heightDp - 2 * marginDp - 2 * paddingDp - (if (header) BUTTON_DP + gapDp else 0) - gapDp - BUTTON_DP

  companion object {
    /** A button row with its touch area. */
    private const val BUTTON_DP = 64
    /** A labelled text field, with room for larger text. */
    const val FIELD_DP = 128
    private const val ROOMY_FROM_DP = 440
    val ROOMY = HomeDialogFit(marginDp = 12, paddingDp = 36, gapDp = 18, header = true)
    /** Keyboard up on a low screen: the title gives its room to the field (Cancel still closes). */
    val TIGHT = HomeDialogFit(marginDp = 8, paddingDp = 16, gapDp = 12, header = false)

    fun of(heightDp: Int): HomeDialogFit = if (heightDp >= ROOMY_FROM_DP) ROOMY else TIGHT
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
 */
@Composable
internal fun CustomTimerDialog(onStart: (name: String, durationMs: Long) -> Unit, onDismiss: () -> Unit) {
  var name by remember { mutableStateOf("") }
  var minutes by remember { mutableStateOf(5) }
  var seconds by remember { mutableStateOf(0) }
  ApprovedHomeDialog("Custom timer", onDismiss, actions = {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
      TimerChip("Cancel") { onDismiss() }
      TimerChip("Start ${minutes}:%02d".format(seconds), enabled = minutes > 0 || seconds > 0) {
        onStart(HomeTimerName.toStart(name), (minutes * 60 + seconds) * 1000L)
      }
    }
  }) {
    ToolsField("Name (optional)", name, { name = HomeTimerName.typed(it) })
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
    ) {
      DurationStepper("min", minutes, step = 1) { minutes = (minutes + it).coerceIn(0, 180) }
      Text(":", color = ApprovedHomePalette.Text, fontSize = 48.sp, lineHeight = 60.sp)
      DurationStepper("sec", seconds, step = 5) { seconds = (seconds + it + 60) % 60 }
    }
  }
}

@Composable
private fun DurationStepper(label: String, value: Int, step: Int, onChange: (Int) -> Unit) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(label.uppercase(Locale.getDefault()), color = ApprovedHomePalette.Secondary,
        fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.size(8.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      StepButton("−") { onChange(-step) }
      Text("%02d".format(value), color = ApprovedHomePalette.Text, fontSize = 48.sp,
          lineHeight = 60.sp, fontWeight = FontWeight.Normal)
      StepButton("+") { onChange(step) }
    }
  }
}

@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
  Surface(
      color = ApprovedHomePalette.Chrome,
      shape = RoundedCornerShape(16.dp),
      modifier = Modifier.size(68.dp).tvFocusable(RoundedCornerShape(16.dp)) { onClick() },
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
