/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The note open in the sheet, and whose Home it was opened on ([audience]). */
internal data class HomeNoteReading(val id: String, val audience: List<String>?) {
  companion object {
    /** The people whose personal or Family Home is up; null on the shared Home, whoever is near. */
    fun audience(home: WhosThereHomeView): List<String>? = if (home.personal) home.people.map { it.first } else null

    /**
     * The note the sheet shows, or null for no sheet. It hides wherever Home hides the note itself: for guests and in
     * Customize ([HomeNotePlacement.HIDDEN]), and for a card in the widget area also under a personal Home. When the
     * Home changes hands it closes, and a note that has left Home takes its sheet along.
     */
    fun shown(reading: HomeNoteReading?, deck: HomeNoteDeck, placement: HomeNotePlacement, home: WhosThereHomeView): HomeNote? {
      if (reading == null || reading.audience != audience(home)) return null
      val visible = when (placement) {
        HomeNotePlacement.SLOT -> !home.personal
        HomeNotePlacement.STRIP -> true
        HomeNotePlacement.HIDDEN -> false
      }
      return if (visible) deck.notes.firstOrNull { it.id == reading.id } else null
    }
  }
}

/** The whole text of the note that was tapped. It stays on that note when a newer one arrives. */
@Composable
internal fun HomeNoteSheet(state: ShareHomeState, placement: HomeNotePlacement, home: WhosThereHomeView) {
  val reading = state.reading.value
  val shown = HomeNoteReading.shown(reading, state.deck, placement, home)
  // Closed by something else: it must not come back by itself later.
  LaunchedEffect(reading, shown == null) { if (shown == null) state.reading.value = null }
  val note = shown ?: return
  val context = LocalContext.current
  val close = { state.reading.value = null }
  ApprovedHomeDialog(noteTitle(note), onDismiss = close, actions = {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically) {
      note.url?.let { url ->
        ApprovedHomeTextButton("Open", Modifier.heightIn(min = 64.dp)) { close(); ShareFeature.openLink(context, url) }
      }
      ApprovedHomeTextButton("Dismiss", Modifier.heightIn(min = 64.dp).semantics { contentDescription = "Dismiss note" }) {
        close()
        state.dismiss(note)
      }
    }
  }) {
    Text(note.whole, color = ApprovedHomePalette.Text, fontSize = 28.sp, lineHeight = 40.sp,
        modifier = Modifier.fillMaxWidth().remoteScrollStop())
    // Below the text and a stop of its own: that is how a TV remote gets to the end of a long note.
    Text(HomeNoteTime.byline(note, HomeNoteStore.zone(), rememberUse24HourClock()), color = ApprovedHomePalette.Secondary,
        fontSize = 20.sp, lineHeight = 28.sp, modifier = Modifier.fillMaxWidth().remoteScrollStop())
  }
}
