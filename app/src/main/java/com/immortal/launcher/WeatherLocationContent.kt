/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.immortal.launcher.settings.WeatherSettings
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Settings › Widgets › Weather › Location: automatic, or a city found by name. */
@Composable
internal fun WeatherLocationContent() {
  val context = LocalContext.current
  // Also moves when another Portal in the household changes the place.
  val revision = Weather.placeRevision
  val chosen = remember(revision) { WeatherPlaceConfig.chosen(context) }
  val detected by produceState(Weather.detectedCity(context), revision) {
    if (chosen == null) withContext(Dispatchers.IO) { Weather.coordinates(context) }
    value = Weather.detectedCity(context)
  }
  var search by remember { mutableStateOf<PlaceSearchState>(PlaceSearchState.Idle) }
  var saveFailed by remember { mutableStateOf(false) }

  fun choose(place: WeatherPlace?) {
    if (place == chosen) { // nothing to save or look up again
      search = PlaceSearchState.Idle
      saveFailed = false
      return
    }
    val applied = WeatherSettings.domain.apply(context,
        JSONObject().put(WeatherSettings.LOCATION, place?.encode().orEmpty()))
    saveFailed = WeatherSettings.LOCATION !in applied
    if (!saveFailed) search = PlaceSearchState.Idle
  }

  Column {
    Card {
      SelectableRow("Automatic",
          if (detected.isBlank()) "From your internet connection" else "$detected, from your internet connection",
          selected = chosen == null) { choose(null) }
      chosen?.let {
        Divider()
        SelectableRow(it.city, it.region, selected = true) {}
      }
    }
    SettingsCardGap()
    WeatherPlaceSearchForm(search) { search = it }
    val note = if (saveFailed) "The location could not be saved. Your settings are unchanged." else search.message
    if (note != null) Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { SettingsStatusLine(note) }
    if (search.places.isNotEmpty()) {
      SettingsCardGap()
      Card {
        search.places.forEachIndexed { index, place ->
          if (index > 0) Divider()
          SelectableRow(place.city, place.region, selected = place == chosen) { choose(place) }
        }
      }
    }
  }
}

/** The city field and its button; a newer search replaces one still waiting. */
@Composable
private fun WeatherPlaceSearchForm(state: PlaceSearchState, onState: (PlaceSearchState) -> Unit) {
  val scope = rememberCoroutineScope()
  val keyboard = LocalSoftwareKeyboardController.current
  var query by remember { mutableStateOf("") }
  var running by remember { mutableStateOf<Job?>(null) }

  fun submit() {
    if (!WeatherPlaceSearch.canSearch(query)) return
    val asked = query.trim()
    keyboard?.hide()
    running?.cancel()
    onState(PlaceSearchState.Searching())
    running = scope.launch {
      val result = PlaceGeocoder.await(scope, onSlow = { onState(PlaceSearchState.Searching(slow = true)) }) {
        WeatherPlaceSearch.search(asked, Locale.getDefault().language, PlaceGeocoder::fetch)
      } ?: PlaceSearchResult.Unavailable
      onState(PlaceSearchState.Done(asked, result))
    }
  }

  IosTextField(query, { query = it }, "City or town",
      modifier = Modifier.padding(bottom = 14.dp),
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
      keyboardActions = KeyboardActions(onSearch = { submit() }))
  PrimaryPillButton(if (state is PlaceSearchState.Searching) "Searching…" else "Search",
      enabled = WeatherPlaceSearch.canSearch(query)) { submit() }
}
