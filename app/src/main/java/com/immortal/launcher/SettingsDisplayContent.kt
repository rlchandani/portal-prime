/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import com.immortal.launcher.jarvis.LocalJarvisPulse
import com.immortal.launcher.jarvis.SettingsJarvisPulse
import com.immortal.launcher.jarvis.jarvisPulse

import androidx.compose.foundation.background
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

private data class BrightnessSnapshot(
    val canWrite: Boolean,
    val brightness: Int,
    val autoBrightness: Boolean,
)

private data class DisplaySnapshot(
    val canWrite: Boolean,
    val brightness: Int,
    val autoBrightness: Boolean,
    val volume: Int,
    val nightShift: DisplayControl.NightShift,
)

/**
 * The "Display" detail: screen brightness + auto-brightness (real system settings via
 * [DisplayControl], needing the WRITE_SETTINGS grant), and Night Shift — a launcher-drawn warm tint
 * over a nightly window. Brightness rows gate on the write permission; if it's not held we show a
 * "grant" nav row that opens the system screen.
 */
/** Which parts of the Display editor a page shows; Media volume lives in Sounds. */
internal enum class DisplayPart { BRIGHTNESS, VOLUME, NIGHT_SHIFT }

private const val WARMTH_MIN = 0
private const val WARMTH_MAX = 100
private const val WARMTH_STEP = 10

@Composable
internal fun DisplaySection(parts: Set<DisplayPart>) {
  val context = LocalContext.current
  val writes = remember(context.applicationContext) { DisplayWrites.queue(context) }
  var snapshot by remember(context) { mutableStateOf<DisplaySnapshot?>(null) }
  var loadFailed by remember(context) { mutableStateOf(false) }
  var editRevision by remember(context) { mutableStateOf(0) }
  var brightnessRevision by remember(context) { mutableStateOf(0) }
  var confirmedBrightness by remember(context) { mutableStateOf<BrightnessSnapshot?>(null) }
  var brightnessError by remember(context) { mutableStateOf<String?>(null) }
  var brightnessReadback by remember(context) { mutableStateOf<Job?>(null) }
  var latestBrightnessEdit by remember(context) { mutableStateOf<DisplayEdit?>(null) }
  val scope = rememberCoroutineScope()
  val lifecycleOwner = LocalLifecycleOwner.current
  val pageActive = LocalApprovedLauncherPageActive.current
  LaunchedEffect(context, lifecycleOwner, pageActive) {
    if (!pageActive) return@LaunchedEffect
    // The retained pane owner follows both the parent lifecycle and pane activation. There is
    // one initial/resume load, and leaving RESUMED cancels publication of an unfinished read.
    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      loadFailed = false
      val revision = editRevision
      val loaded = withContext(Dispatchers.IO) {
        // A pane can resume while its final drag value is still being applied in the background.
        writes.awaitIdle()
        runCatching {
          DisplaySnapshot(
              canWrite = DisplayControl.canWrite(context),
              brightness = DisplayControl.brightnessPercent(context),
              autoBrightness = DisplayControl.autoBrightness(context),
              volume = DisplayControl.mediaVolumePercent(context),
              nightShift = DisplayControl.nightShift(context),
          )
        }.getOrNull()
      }
      loadFailed = loaded == null
      // Keep real cached values during a refresh, but never replace a newer slider/toggle edit
      // with a system read that started before that edit.
      if (loaded != null && revision == editRevision) {
        snapshot = loaded
        confirmedBrightness = BrightnessSnapshot(loaded.canWrite, loaded.brightness, loaded.autoBrightness)
        brightnessError = null
      }
    }
  }
  LaunchedEffect(context, lifecycleOwner, pageActive) {
    if (!pageActive) return@LaunchedEffect
    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      DisplayLevelChanges.observe(context).collectLatest {
        // A drag here reports its own steps too: wait until it is still, then show what the Portal really has.
        delay(DisplayLevelChanges.SETTLE_MS)
        val revision = editRevision
        val shown = snapshot?.volume ?: return@collectLatest
        val (levels, volume) = withContext(Dispatchers.IO) {
          writes.awaitIdle()
          runCatching {
            BrightnessSnapshot(DisplayControl.canWrite(context), DisplayControl.brightnessPercent(context),
                DisplayControl.autoBrightness(context)) to DisplayControl.mediaVolumeShown(context, shown)
          }.getOrNull()
        } ?: return@collectLatest
        if (revision != editRevision) return@collectLatest
        snapshot = snapshot?.copy(canWrite = levels.canWrite, brightness = levels.brightness,
            autoBrightness = levels.autoBrightness, volume = volume)
        confirmedBrightness = levels
      }
    }
  }
  val display = snapshot
  // The first snapshot arrives after the page is up; Night Shift's rows follow a frame later so
  // the whole editor never composes and measures in a single frame.
  val laterParts = rememberFrameAfter(display != null)
  if (display == null) {
    // Until the first snapshot arrives there are no writable rows or invented control values.
    FooterNote(if (loadFailed) "Display settings could not be loaded. Reopen this page to try again."
        else "Loading display settings…")
    return
  }
  fun updateDisplay(update: (DisplaySnapshot) -> DisplaySnapshot) {
    snapshot = snapshot?.let(update)
    editRevision++
  }
  fun beginBrightnessEdit(edit: DisplayEdit) {
    latestBrightnessEdit = edit
    brightnessReadback?.cancel()
    brightnessRevision++
    brightnessError = null
  }
  fun reconcileBrightness(expected: DisplayEdit) {
    brightnessReadback?.cancel()
    val revision = brightnessRevision
    brightnessReadback = scope.launch {
      val actual = withContext(Dispatchers.IO) {
        writes.awaitIdle()
        runCatching {
          BrightnessSnapshot(
              DisplayControl.canWrite(context),
              DisplayControl.brightnessPercent(context),
              DisplayControl.autoBrightness(context),
          )
        }.getOrNull()
      }
      // A later brightness edit owns the UI; volume and tint edits must not invalidate this read.
      if (revision != brightnessRevision) return@launch
      val observed = actual ?: confirmedBrightness
      if (observed != null) {
        snapshot = snapshot?.copy(canWrite = observed.canWrite, brightness = observed.brightness,
            autoBrightness = observed.autoBrightness)
      }
      if (actual == null) {
        brightnessError = "Brightness change could not be verified."
      } else {
        confirmedBrightness = actual
        val applied = actual.canWrite && when (expected) {
          is DisplayEdit.Brightness -> !actual.autoBrightness && actual.brightness == expected.percent.coerceIn(1, 100)
          is DisplayEdit.AutoBrightness -> actual.autoBrightness == expected.enabled
          is DisplayEdit.Volume -> false
        }
        brightnessError = if (applied) null else "Brightness change could not be applied."
      }
    }
  }
  fun updateNightShift(update: (DisplayControl.NightShift) -> DisplayControl.NightShift) {
    updateDisplay { it.copy(nightShift = update(it.nightShift)) }
  }
  val brightness = display.brightness
  val volume = display.volume
  val ns = display.nightShift

  // Jarvis pointing at one of these controls rings the card that holds it.
  val pulse = SettingsJarvisPulse.displayCard(LocalJarvisPulse.current)
  if (DisplayPart.BRIGHTNESS in parts) {
    ApprovedSettingsSectionLabel("Brightness")
    Card(Modifier.jarvisPulse(pulse == SettingsJarvisPulse.DisplayCard.BRIGHTNESS)) {
      if (!display.canWrite) {
        NavRow(
            title = "Allow brightness control",
            value = "Grant",
        ) { DisplayControl.requestWriteAccess(context) }
      } else {
        // Brightness slider row.
        Row(
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = Sizes.rowMinHeight)
                .padding(horizontal = 28.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Brightness", color = IosLabel, fontSize = Sizes.rowTitle, modifier = Modifier.width(240.dp))
          androidx.compose.material3.Slider(
              value = brightness.toFloat(),
              onValueChange = {
                val percent = it.toInt()
                // A manual brightness write also turns adaptive brightness off.
                beginBrightnessEdit(DisplayEdit.Brightness(percent))
                updateDisplay { current -> current.copy(brightness = percent, autoBrightness = false) }
                writes.submit(DisplayEdit.Brightness(percent))
              },
              onValueChangeFinished = {
                // Finishing an older drag must not supersede a newer auto-brightness toggle.
                val edit = latestBrightnessEdit
                if (edit is DisplayEdit.Brightness) reconcileBrightness(edit)
              },
              valueRange = 1f..100f,
              colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = IosBlue,
                  activeTrackColor = IosBlue, inactiveTrackColor = IosDivider),
              modifier = Modifier.weight(1f).semantics { contentDescription = "Adjust brightness" },
          )
          Text("$brightness%", color = IosSecondary, fontSize = Sizes.rowValue,
              modifier = Modifier.width(90.dp), textAlign = TextAlign.End)
        }
        Divider()
        ToggleRow(
            title = "Auto-brightness",
            checked = display.autoBrightness,
            onChange = { on ->
              beginBrightnessEdit(DisplayEdit.AutoBrightness(on))
              updateDisplay { it.copy(autoBrightness = on) }
              writes.submit(DisplayEdit.AutoBrightness(on))
              reconcileBrightness(DisplayEdit.AutoBrightness(on))
            },
        )
      }
    }
    brightnessError?.let {
      Text(it, color = IosRed, fontSize = Sizes.rowSub,
          modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp))
    }
    FooterNote("Adjust the screen brightness, or let it adapt to the room automatically.")
  }
  if (DisplayPart.VOLUME in parts) {
    ApprovedSettingsSectionLabel("Volume")
    Card(Modifier.jarvisPulse(pulse == SettingsJarvisPulse.DisplayCard.VOLUME)) {
      Row(
          modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = Sizes.rowMinHeight)
              .padding(horizontal = 28.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("Media volume", color = IosLabel, fontSize = Sizes.rowTitle, modifier = Modifier.width(240.dp))
        androidx.compose.material3.Slider(
            value = volume.toFloat(),
            onValueChange = {
              val percent = it.toInt()
              updateDisplay { current -> current.copy(volume = percent) }
              writes.submit(DisplayEdit.Volume(percent))
            },
            valueRange = 0f..100f,
            colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = IosBlue,
                activeTrackColor = IosBlue, inactiveTrackColor = IosDivider),
            modifier = Modifier.weight(1f).semantics { contentDescription = "Adjust media volume" },
        )
        Text("$volume%", color = IosSecondary, fontSize = Sizes.rowValue,
            modifier = Modifier.width(90.dp), textAlign = TextAlign.End)
      }
    }
    FooterNote("Sets the media playback volume (music and videos).")
  }
  if (DisplayPart.NIGHT_SHIFT in parts && laterParts) {
    SectionLabel("Night Shift")
    Card(Modifier.jarvisPulse(pulse == SettingsJarvisPulse.DisplayCard.NIGHT_SHIFT)) {
      ToggleRow(
          title = "Night Shift",
          checked = ns.enabled,
          onChange = { on ->
            DisplayControl.setNightShiftEnabled(context, on)
            updateNightShift { it.copy(enabled = on) }
          },
      )
      if (ns.enabled) {
        Divider()
        // Times open the same clock editor as every other time row; warmth is a level slider.
        ApprovedClockTimeSetting("From", ns.startMin, null, enabled = true) { next ->
          DisplayControl.setNightShiftStart(context, next)
          updateNightShift { it.copy(startMin = next) }
        }
        Divider()
        ApprovedClockTimeSetting("Until", ns.endMin, null, enabled = true) { next ->
          DisplayControl.setNightShiftEnd(context, next)
          updateNightShift { it.copy(endMin = next) }
        }
        Divider()
        SettingsSliderRow("Warmth", null, ns.strength, WARMTH_MIN, WARMTH_MAX, WARMTH_STEP, { "$it%" }) { next ->
          DisplayControl.setNightShiftStrength(context, next)
          updateNightShift { it.copy(strength = next) }
        }
      }
    }
    FooterNote("Warms the screen with an amber tint during the night window, easier on the eyes after dark.")
    if (ns.enabled && ns.startMin == ns.endMin) FooterNote("Night Shift starts and ends at the same time, so it never runs.")
  }
}
