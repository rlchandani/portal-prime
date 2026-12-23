/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.immortal.launcher.settings.SettingsChoicePolicy

private val SliderRowPaddingH = 28.dp
private val SliderRowPaddingV = 18.dp

/**
 * The level a finger chose on a slider: shown while it drags and until the save has answered. A refused save then gives
 * the saved level back (it stayed on the refused one until the page was left), and a level changed elsewhere meanwhile
 * never moves the thumb under a finger.
 */
internal class SettingsSliderDraft {
    private var chosen by mutableStateOf<Int?>(null)

    /** The finger lifted on a new level, and its save has not answered yet. */
    var saving by mutableStateOf(false)
        private set

    fun shown(saved: Int): Int = chosen ?: saved

    fun drag(level: Int) { chosen = level; saving = false }

    /** The level to save now that the finger lifted; null when it is the [saved] one. */
    fun lift(saved: Int): Int? {
        val level = chosen?.takeIf { it != saved }
        chosen = level
        saving = level != null
        return level
    }

    /**
     * Once composed after a [lift]: rows that save in the background are off ([enabled]) until the answer, the others
     * have it already. A row turned off under the finger drops the drag too.
     */
    fun settle(enabled: Boolean) {
        if (enabled != saving) return
        chosen = null
        saving = false
    }
}

@Composable
internal fun rememberSettingsSliderDraft(enabled: Boolean = true): SettingsSliderDraft {
    val draft = remember { SettingsSliderDraft() }
    LaunchedEffect(draft.saving, enabled) { draft.settle(enabled) }
    return draft
}

/**
 * A level as the approved mock draws it: title and value on one line, a full-width slider below.
 * The finger only moves local state; [onCommit] runs once, when it lifts, so dragging never
 * floods the settings writers. The value snaps to the editor's own [step] and bounds.
 */
@Composable
internal fun SettingsSliderRow(
    title: String,
    help: String?,
    value: Int,
    min: Int,
    max: Int,
    step: Int,
    format: (Int) -> String,
    enabled: Boolean = true,
    onCommit: (Int) -> Unit,
) {
    val draft = rememberSettingsSliderDraft(enabled)
    val shown = draft.shown(value)
    Column(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = Sizes.rowMinHeight)
            .padding(horizontal = SliderRowPaddingH, vertical = SliderRowPaddingV),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ApprovedSettingsLabel(title, help, Modifier.weight(1f).padding(end = 24.dp))
            Text(format(shown), color = IosSecondary, fontSize = Sizes.rowValue)
        }
        Slider(
            value = shown.toFloat(),
            onValueChange = { draft.drag(SettingsChoicePolicy.snap(it, min, max, step)) },
            onValueChangeFinished = { draft.lift(value)?.let(onCommit) },
            valueRange = min.toFloat()..max.toFloat(),
            enabled = enabled,
            colors = SliderDefaults.colors(thumbColor = IosBlue, activeTrackColor = IosBlue, inactiveTrackColor = IosDivider),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Adjust ${title.lowercase()}" },
        )
    }
}
