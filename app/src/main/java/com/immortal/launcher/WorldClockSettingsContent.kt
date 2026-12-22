/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Date
import java.util.TimeZone

/** A curated set of cities for the world-clock picker (label → IANA tz id). */
private val WORLD_CLOCK_CITIES =
    listOf(
        "Cupertino" to "America/Los_Angeles",
        "Denver" to "America/Denver",
        "New York" to "America/New_York",
        "São Paulo" to "America/Sao_Paulo",
        "London" to "Europe/London",
        "Paris" to "Europe/Paris",
        "Berlin" to "Europe/Berlin",
        "Cape Town" to "Africa/Johannesburg",
        "Dubai" to "Asia/Dubai",
        "Mumbai" to "Asia/Kolkata",
        "Singapore" to "Asia/Singapore",
        "Tokyo" to "Asia/Tokyo",
        "Sydney" to "Australia/Sydney",
    )

/** The world-clock locations: find any city or country, name the clocks, and pick from popular cities. The widgets
 * show the first four in selection order. Back returns to the main settings page. */
@Composable
internal fun WorldClockScreen(onBack: () -> Unit) {
  SettingsScaffold(
      title = "World clock",
      subtitle =
          "Choose locations in display order. The widget fits complete clocks, up to four.",
      onBack = onBack,
  ) { WorldClockContent() }
}

/** Inlinable body of the World clock screen — rendered by [WorldClockScreen] (standalone Activity
 *  host) and by the two-panel settings detail panel. */
@Composable
internal fun WorldClockContent() {
  val context = LocalContext.current
  var clocks by remember { mutableStateOf(WorldClocks.load(context)) }
  var renaming by remember { mutableStateOf<WorldClockRename?>(null) }
  fun save(next: List<WorldClock>) {
    clocks = next
    WorldClocks.save(context, next)
  }

  Column {
    WorldClockSearch(clocks,
        onAdd = { save(WorldClocks.add(clocks, it.zone, it.city, DeviceZoneData::sameClock)) },
        onRename = { clock, suggestion -> renaming = WorldClockRename(clock, suggestion) })
    FeatureStatusNote(FeatureRegistry.WORLD_CLOCK_SEARCH,
        Modifier.padding(horizontal = SettingsSpacing.TEXT_INSET_DP.dp).padding(top = SettingsSpacing.CARD_GAP_DP.dp))
    WorldClockChosen(clocks, onRename = { renaming = WorldClockRename(it, it.label) },
        onRemove = { save(WorldClocks.remove(clocks, it.zone)) })
    SectionLabel("Popular cities")
    // Plain card rows in the page's own scroll (no bounded list that clips its last row), each its
    // own deferred slot so the 13 cities are composed a few per frame when the page opens.
    Card {
      SettingsStagedCardRows(WORLD_CLOCK_CITIES, itemKey = { it.second }) { (label, zone) ->
        val rank = remember(clocks, zone) { clocks.indexOfFirst { DeviceZoneData.sameClock(it.zone, zone) } }
        WorldClockCityRow(label, zone, rank) { add ->
          save(if (add) WorldClocks.add(clocks, zone, label, DeviceZoneData::sameClock)
              else clocks.filterNot { DeviceZoneData.sameClock(it.zone, zone) })
        }
      }
    }
    FooterNote(
        "Tip: resize the widget to see more clocks. Re-pick a city to move it to the end of the order.")
  }
  renaming?.let { asked ->
    WorldClockRenameDialog(asked, onDismiss = { renaming = null }) { name ->
      save(WorldClocks.rename(clocks, asked.clock.zone, name))
      renaming = null
    }
  }
}

/** A clock being renamed, and the name its dialog starts with. */
internal data class WorldClockRename(val clock: WorldClock, val suggestion: String)

/** The chosen clocks in widget order, each with Rename and Remove. */
@Composable
private fun WorldClockChosen(clocks: List<WorldClock>, onRename: (WorldClock) -> Unit, onRemove: (WorldClock) -> Unit) {
  SectionLabel("Your clocks")
  Card {
    if (clocks.isEmpty()) ApprovedEditorsEmpty("No clocks yet. Search above, or pick a popular city below.")
    val now = remember { Date() }
    val times = rememberZoneTimes(remember(clocks) { clocks.map { it.zone } })
    clocks.forEachIndexed { index, clock ->
      key(clock.zone) {
        if (index > 0) Divider()
        val difference = times?.let { all ->
          all.at(clock.zone, now)?.let { WorldClocks.difference(now, it, TimeZone.getDefault()) } ?: "unknown time zone"
        }
        ApprovedEditorsCollectionRow(clock.label,
            detail = listOfNotNull(if (index < WorldClocks.ON_WIDGET) "#${index + 1}" else "hidden",
                clock.zone.replace('_', ' '), difference).joinToString(" · "),
            onRemove = { onRemove(clock) }, action = "Rename", onAction = { onRename(clock) })
      }
    }
  }
}

@Composable
private fun WorldClockRenameDialog(asked: WorldClockRename, onDismiss: () -> Unit, onSave: (String) -> Unit) {
  var draft by remember(asked) { mutableStateOf(asked.suggestion.take(WorldClocks.MAX_NAME)) }
  ApprovedSettingsDialog("Rename ${asked.clock.label}", onDismiss = onDismiss,
      help = "Up to ${WorldClocks.MAX_NAME} letters. Leave it empty to show ${worldClockCity(asked.clock.zone)}.") {
    Column {
      ApprovedEditorsField("Name", draft, { draft = it.take(WorldClocks.MAX_NAME) })
      ApprovedEditorsActions("Save", onCancel = onDismiss) { onSave(draft) }
    }
  }
}

/** One city: tapping toggles it. [rank] is its place in the clocks, -1 when not chosen; a chosen city shows its place in the widget (or "hidden" past four). */
@Composable
private fun WorldClockCityRow(label: String, zone: String, rank: Int, onChange: (Boolean) -> Unit) {
  val on = rank >= 0
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .defaultMinSize(minHeight = Sizes.rowMinHeight)
              .tvFocusableRow(focusFill = IosFocusTint, role = null) {
                onChange(!on)
              }
              .semantics {
                role = Role.Switch
                toggleableState = ToggleableState(on)
              }
              .padding(horizontal = 28.dp, vertical = 22.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(label, color = IosLabel, fontSize = Sizes.rowTitle)
      Text(
          zone.replace('_', ' '),
          color = IosSecondary,
          fontSize = Sizes.rowSub,
          modifier = Modifier.padding(top = 2.dp),
      )
    }
    if (on && rank in 0..3) {
      Text(
          "#${rank + 1}",
          color = IosBlue,
          fontSize = Sizes.rowSub,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(end = 14.dp),
      )
    } else if (on) {
      Text("hidden", color = IosSecondary, fontSize = Sizes.rowSub, modifier = Modifier.padding(end = 14.dp))
    }
    ApprovedSettingsSwitch(on)
  }
}
