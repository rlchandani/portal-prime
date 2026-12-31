/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume
import kotlinx.coroutines.delay

internal val ShareNoteAmber = Color(0xFFE8C35A)
private const val UNDO_MS = 6_000L
private const val CHIME_BUBBLE_MS = 4_000L

/** Home's view of shared notes: the note in front and those behind it, plus the Dismiss → Undo window. */
@Stable
internal class ShareHomeState(
    val deck: HomeNoteDeck,
    val undoId: String?,
    val restored: Boolean,
    /** The note open in [HomeNoteSheet]. Its own state, so opening the sheet doesn't compose Home again. */
    val reading: MutableState<HomeNoteReading?>,
    val next: () -> Unit,
    val read: (HomeNote) -> Unit,
    val dismiss: (HomeNote) -> Unit,
    val undo: () -> Unit,
) {
  val note: HomeNote? get() = deck.front
}

/**
 * INTEGRATOR: call once in HomeActivity's Home tab, then feed [homeNotePlacement] with
 * `HomeSlots.emptySlots(widgets, 0).isNotEmpty()` and `editMode`. Applies the 4:00 AM clear with
 * one deadline timer (no polling) and on resume.
 */
@Composable
internal fun rememberShareHomeState(): ShareHomeState {
  val context = LocalContext.current.applicationContext
  val notes by remember { HomeNoteStore.notes(context) }.collectAsState()
  var pick by remember { mutableStateOf(HomeNotePick()) }
  val reading = remember { mutableStateOf<HomeNoteReading?>(null) }
  var undoId by remember { mutableStateOf<String?>(null) }
  var restored by remember { mutableStateOf(false) }
  OnResume { HomeNoteStore.clearIfDue(context) }
  LaunchedEffect(notes.active) {
    val wait = HomeNoteStore.nextClearInMs(context) ?: return@LaunchedEffect
    delay(wait + 1_000)
    HomeNoteStore.clearIfDue(context)
  }
  LaunchedEffect(undoId) { if (undoId != null) { delay(UNDO_MS); undoId = null } }
  LaunchedEffect(restored) { if (restored) { delay(UNDO_MS / 2); restored = false } }
  // Guest mode keeps shared notes off Home; they come back when it ends.
  val guestsHideNotes = rememberGuestHides(GuestContent.SHARED_PHOTO_NOTES)
  val deck = remember(notes.active, pick, guestsHideNotes) { HomeNoteDeck.of(notes.active, pick, guestsHide = guestsHideNotes) }
  return remember(deck, undoId, restored) {
    ShareHomeState(deck, undoId, restored, reading,
        next = { pick = deck.next() },
        read = {
          // A memo has nothing to read: it is played by hand in Tools › Notes.
          if (it.isMemo) context.openTool("notes")
          else reading.value = HomeNoteReading(it.id, HomeNoteReading.audience(WhosThere.homeView.value))
        },
        dismiss = { pick = deck.without(it.id); ShareFeature.dismiss(context, it.id); undoId = it.id; restored = false },
        undo = {
          undoId?.let { pick = deck.putBack(it); ShareFeature.undo(context, it) }
          undoId = null
          restored = true
        })
  }
}

/** The note in a free page-1 slot (1 column × full height), like the prototype's amber card. */
@Composable
internal fun HomeNoteCard(state: ShareHomeState, modifier: Modifier = Modifier) {
  val note = state.note ?: return
  val context = LocalContext.current
  val zone = remember { HomeNoteStore.zone() }
  val shape = RoundedCornerShape(24.dp)
  if (currentLayoutClass().compact) {
    HomeNoteCompactCard(state, note, modifier.border(3.dp, ShareNoteAmber, shape).background(ApprovedHomePalette.Card, shape))
    return
  }
  Box(modifier.border(3.dp, ShareNoteAmber, shape).background(ApprovedHomePalette.Card, shape)) {
    Column(Modifier.fillMaxSize().padding(30.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
          Text(noteTitle(note), color = ApprovedHomePalette.Secondary, fontSize = 24.sp, maxLines = 1)
          state.deck.position?.let { Text(it, color = ApprovedHomePalette.Secondary, fontSize = 20.sp, maxLines = 1) }
        }
        DismissButton { state.dismiss(note) }
      }
      Text(note.summary, color = ApprovedHomePalette.Text, fontSize = 30.sp, lineHeight = 40.sp,
          overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp).weight(1f).fillMaxWidth()
              .tvFocusable(RoundedCornerShape(12.dp), focusScale = 1f, onClickLabel = readLabel(note)) { state.read(note) })
      if (note.url != null || state.deck.hasMore) {
        // Below the text: beside the title there is no room for it in the narrow column.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          note.url?.let { url -> ApprovedHomeTextButton("Open", NoteButton, onClick = { ShareFeature.openLink(context, url) }) }
          if (state.deck.hasMore) NextButton(state.next)
        }
      }
      Text(HomeNoteTime.byline(note, zone, rememberUse24HourClock()), color = ApprovedHomePalette.Secondary, fontSize = 20.sp)
    }
  }
}

/**
 * The height budget of the note card on the small Portal, whose slot is only about 190 dp tall when it is turned. The
 * card is drawn from these numbers, so at least one whole line of the note always fits.
 */
internal object HomeNoteCompact {
  const val PADDING_DP = 10
  const val BUTTON_DP = 64
  const val LINE_SP = 30
  const val BYLINE_SP = 28

  /** Whole lines of the note in a card of [cardDp]. A link's Open button makes the last row as tall as a button. */
  fun textLines(cardDp: Int, fontScale: Float, link: Boolean): Int {
    val byline = BYLINE_SP * fontScale
    val last = if (link) maxOf(byline, BUTTON_DP.toFloat()) else byline
    return ((cardDp - 2 * PADDING_DP - BUTTON_DP - last) / (LINE_SP * fontScale)).toInt()
  }
}

/** Next sits in the header and Open beside the byline, so the buttons take no height of their own from the text. */
@Composable
private fun HomeNoteCompactCard(state: ShareHomeState, note: HomeNote, modifier: Modifier) {
  val context = LocalContext.current
  val zone = remember { HomeNoteStore.zone() }
  Column(modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = HomeNoteCompact.PADDING_DP.dp)) {
    Row(Modifier.fillMaxWidth().height(HomeNoteCompact.BUTTON_DP.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(state.deck.position ?: noteTitle(note), color = ApprovedHomePalette.Secondary, fontSize = 20.sp,
          maxLines = 1, modifier = Modifier.weight(1f))
      if (state.deck.hasMore) NextButton(state.next)
      DismissButton { state.dismiss(note) }
    }
    Text(note.shortSummary, color = ApprovedHomePalette.Text, fontSize = 24.sp, lineHeight = HomeNoteCompact.LINE_SP.sp,
        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).fillMaxWidth()
            .tvFocusable(RoundedCornerShape(12.dp), focusScale = 1f, onClickLabel = readLabel(note)) { state.read(note) })
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(HomeNoteTime.byline(note, zone, rememberUse24HourClock()), color = ApprovedHomePalette.Secondary, fontSize = 20.sp,
          lineHeight = HomeNoteCompact.BYLINE_SP.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      note.url?.let { url ->
        ApprovedHomeTextButton("Open", Modifier.height(HomeNoteCompact.BUTTON_DP.dp), onClick = { ShareFeature.openLink(context, url) })
      }
    }
  }
}

/** The note as a one-line strip in the greeting row, when page 1 has no free slot. */
@Composable
internal fun HomeNoteStrip(state: ShareHomeState, modifier: Modifier = Modifier) {
  val note = state.note ?: return
  val context = LocalContext.current
  val zone = remember { HomeNoteStore.zone() }
  val shape = RoundedCornerShape(22.dp)
  Row(modifier.fillMaxWidth().heightIn(min = 96.dp).border(3.dp, ShareNoteAmber, shape)
      .background(ApprovedHomePalette.Card, shape).padding(start = 28.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
      verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).heightIn(min = 64.dp)
        .tvFocusable(RoundedCornerShape(12.dp), focusScale = 1f, onClickLabel = readLabel(note)) { state.read(note) },
        verticalArrangement = Arrangement.Center) {
      Text(note.summary, color = ApprovedHomePalette.Text, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(listOfNotNull(state.deck.position, HomeNoteTime.byline(note, zone, rememberUse24HourClock())).joinToString(" · "),
          color = ApprovedHomePalette.Secondary, fontSize = 20.sp)
    }
    note.url?.let { url -> ApprovedHomeTextButton("Open", NoteButton, onClick = { ShareFeature.openLink(context, url) }) }
    if (state.deck.hasMore) NextButton(state.next)
    DismissButton { state.dismiss(note) }
  }
}

private fun readLabel(note: HomeNote): String = if (note.isMemo) "Open the voice memo" else "Read the whole note"
private val NoteButton = Modifier.heightIn(min = 64.dp)

internal fun noteTitle(note: HomeNote): String = if (note.url != null) "Link" else "Note"

@Composable
private fun NextButton(onClick: () -> Unit) =
    ApprovedHomeTextButton("Next", NoteButton.semantics { contentDescription = "Next note" }, onClick = onClick)

@Composable
private fun DismissButton(onClick: () -> Unit) {
  Box(Modifier.size(64.dp).semantics { contentDescription = "Dismiss note" }
      .tvFocusable(CircleShape, onClick = onClick).background(ApprovedHomePalette.Chrome, CircleShape),
      contentAlignment = Alignment.Center) {
    Text("✕", color = ApprovedHomePalette.Text, fontSize = 24.sp)
  }
}

/** "Note dismissed · Undo" for 6 s, then "Note is back on Home" after Undo. Place over the dock. */
@Composable
internal fun ShareHomeToasts(state: ShareHomeState, modifier: Modifier = Modifier) {
  val shape = RoundedCornerShape(40.dp)
  when {
    state.undoId != null -> Row(modifier.background(Color(0xFFF1F2F4), shape).padding(start = 34.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Text("Note dismissed", color = Color(0xFF16181C), fontSize = 24.sp)
      Box(Modifier.heightIn(min = 56.dp).tvFocusable(RoundedCornerShape(28.dp), onClick = state.undo)
          .padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text("Undo", color = Color(0xFF0B6B57), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
      }
    }
    state.restored -> Box(modifier.background(Color(0xFFF1F2F4), shape).padding(horizontal = 34.dp, vertical = 20.dp)) {
      Text("✓  Note is back on Home", color = Color(0xFF16181C), fontSize = 24.sp)
    }
  }
}

/** The "Soft chime" bubble in the header for a few seconds after a note chimed. */
@Composable
internal fun HomeNoteChimeBubble(modifier: Modifier = Modifier) {
  val chimedAt by HomeNoteStore.chimedAt.collectAsState()
  var visible by remember { mutableStateOf(false) }
  LaunchedEffect(chimedAt) {
    if (chimedAt == 0L) return@LaunchedEffect
    visible = true; delay(CHIME_BUBBLE_MS); visible = false
  }
  if (!visible) return
  Box(modifier.border(2.dp, ShareNoteAmber, RoundedCornerShape(36.dp)).padding(horizontal = 26.dp, vertical = 12.dp)) {
    Text("🔔  Soft chime", color = ApprovedHomePalette.Text, fontSize = 24.sp)
  }
}
