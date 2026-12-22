/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the online half of the search is doing; the offline half answers as you type. */
private sealed interface OnlineSearch {
  data object Idle : OnlineSearch
  data class Searching(val slow: Boolean = false) : OnlineSearch
  data class Done(val query: String, val result: WorldClockOnlineSearch.Result) : OnlineSearch
}

/**
 * "Search any city or country": the Portal's own time zone data answers while you type; "Search online" looks up a
 * smaller place. Picking a place adds its clock, or offers to rename the clock already showing that time zone.
 */
@Composable
internal fun WorldClockSearch(clocks: List<WorldClock>, onAdd: (WorldClockPlace) -> Unit,
    onRename: (WorldClock, String) -> Unit) {
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  val keyboard = LocalSoftwareKeyboardController.current
  var query by remember { mutableStateOf("") }
  var online by remember { mutableStateOf<OnlineSearch>(OnlineSearch.Idle) }
  var running by remember { mutableStateOf<Job?>(null) }
  var added by remember { mutableStateOf<String?>(null) }
  val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
  val searching = WorldClockDirectory.canSearch(query)
  // Built at the first real query, not when the page opens: it reads names for every zone.
  val directory by produceState<WorldClockDirectory?>(null, locale, searching) {
    if (searching && value == null) value = withContext(Dispatchers.Default) { WorldClockDirectory.forDevice(context, locale) }
  }

  fun edit(text: String) {
    query = text
    added = null
    running?.cancel()
    online = OnlineSearch.Idle
  }
  fun searchOnline(from: WorldClockDirectory) {
    val asked = query.trim()
    keyboard?.hide()
    running?.cancel()
    online = OnlineSearch.Searching()
    running = scope.launch {
      val result = PlaceGeocoder.await(scope, onSlow = { online = OnlineSearch.Searching(slow = true) }) {
        WorldClockOnlineSearch.search(asked, locale.language, from, PlaceGeocoder::fetch)
      } ?: WorldClockOnlineSearch.Result.Unavailable
      online = OnlineSearch.Done(asked, result)
    }
  }

  Column {
    SectionLabel("Add a clock", leading = true)
    IosTextField(query, ::edit, "Search any city or country")
    val from = directory
    if (searching && from != null) {
      val more = ((online as? OnlineSearch.Done)?.result as? WorldClockOnlineSearch.Result.Found)?.places.orEmpty()
      // The last answer stays up while the next one is worked out, off the main thread with its zones' rules.
      val answer by produceState<List<FoundPlace>?>(null, from, query, more) {
        value = withContext(Dispatchers.Default) { foundPlaces(ZoneTimes.load(context), (more + from.search(query)).distinct()) }
      }
      val places = answer
      if (!places.isNullOrEmpty()) {
        SettingsCardGap()
        WorldClockPlaces(places, clocks) { place, existing ->
          keyboard?.hide()
          if (existing != null) onRename(existing, place.city)
          else {
            onAdd(place)
            edit("")
            added = place.city
          }
        }
      } else if (places != null && online is OnlineSearch.Idle) {
        SettingsStatusLine("No match in this Portal’s own list. Try searching online.")
      }
      SettingsCardGap()
      val waiting = online as? OnlineSearch.Searching
      if (waiting != null) SettingsStatusLine(if (waiting.slow) "Still searching. The connection is slow." else "Searching online…")
      else CardPillButton("Search online for “${query.trim()}”") { searchOnline(from) }
    }
    if (searching && from == null) SettingsStatusLine("Loading places…")
    val note = searchNote(online) ?: added?.let { "$it added to your clocks." }
    if (note != null) Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { SettingsStatusLine(note) }
  }
}

private fun searchNote(online: OnlineSearch): String? {
  val done = online as? OnlineSearch.Done ?: return null
  return when (val result = done.result) {
    is WorldClockOnlineSearch.Result.Found ->
      if (result.places.isEmpty()) "No places found for “${done.query}”. Check the spelling, or try a larger town nearby." else null
    WorldClockOnlineSearch.Result.Unavailable ->
      "Couldn’t search online. Check this Portal’s internet connection, then try again."
  }
}

/** A place with its difference from here, worked out with the search. */
private data class FoundPlace(val place: WorldClockPlace, val difference: String)

private fun foundPlaces(times: ZoneTimes, places: List<WorldClockPlace>): List<FoundPlace> {
  val now = Date()
  return places.mapNotNull { place ->
    times.at(place.zone, now)?.let { FoundPlace(place, WorldClocks.difference(now, it, TimeZone.getDefault())) }
  }
}

@Composable
private fun WorldClockPlaces(places: List<FoundPlace>, clocks: List<WorldClock>, onPick: (WorldClockPlace, WorldClock?) -> Unit) {
  Card {
    places.forEachIndexed { index, (place, difference) ->
      if (index > 0) Divider()
      val existing = remember(place, clocks) { clocks.firstOrNull { DeviceZoneData.sameClock(it.zone, place.zone) } }
      val detail = when {
        existing == null -> difference
        existing.label == place.city -> "Already added. Tap to rename"
        else -> "Same time as ${existing.label}, already added. Tap to rename it"
      }
      SelectableRow(place.city, listOf(place.area, detail).filter { it.isNotEmpty() }.joinToString(" · "),
          selected = existing != null) { onPick(place, existing) }
    }
  }
}
