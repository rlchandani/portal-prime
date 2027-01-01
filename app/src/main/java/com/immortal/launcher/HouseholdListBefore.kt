/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.theme.LocalApprovedPalette

/**
 * Whether "Used before" has a page with all of it. Off by default and per Portal. Kept in the list's display options'
 * file: Home's card and the sheet read that one anyway.
 */
internal object HouseholdListBeforeConfig {
  private const val KEY_ENABLED = "all_used_before"

  data class Settings(val enabled: Boolean = false)

  private fun prefs(c: Context) = c.getSharedPreferences(HouseholdListConfig.PREFS, Context.MODE_PRIVATE)

  fun load(c: Context): Settings = Settings(prefs(c).getBoolean(KEY_ENABLED, false))

  fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, on).apply()
}

/** The page "Used before": whether it is open and what is chosen on it. Both states are kept when the Portal is turned. */
internal class HouseholdListBefore(savedOpen: MutableState<Boolean>, savedPicked: MutableState<String>) {
  /** A thing to choose; [key] is its name as the list compares names. */
  data class Entry(val name: String, val key: String)

  var open: Boolean by savedOpen
    private set

  /** The chosen keys, one per line: a key never holds a line break. */
  private var picked: String by savedPicked

  val keys: Set<String> get() = picked.split('\n').filter { it.isNotEmpty() }.toSet()

  /** The keys just put on the list, until it has moved to them ([firstAdded]). */
  var added: Set<String> by mutableStateOf(emptySet())
    private set

  fun show() { picked = ""; added = emptySet(); open = true }

  fun close() { picked = ""; open = false }

  /** Closes the page after adding what was chosen. */
  fun closeAdded() { added = keys; close() }

  fun shownAdded() { added = emptySet() }

  fun toggle(key: String) {
    val now = keys
    picked = (if (key in now) now - key else now + key).joinToString("\n")
  }

  /** The chosen names in the page's order. What came onto the list meanwhile is no longer among [entries]. */
  fun chosen(entries: List<Entry>): List<String> = keys.let { now -> entries.filter { it.key in now }.map { it.name } }

  companion object {
    const val MAX = 50

    /** Everything used before that isn't on the list now, the latest first. */
    fun entries(list: HouseholdListState): List<Entry> =
        HouseholdListOps.usedBefore(list, limit = MAX).map { Entry(it, HouseholdListText.norm(it)) }

    /** The place among the open items where the first of [added] stands; null while none is there. */
    fun firstAdded(list: HouseholdListState, added: Set<String>): Int? =
        if (added.isEmpty()) null
        else list.open().indexOfFirst { HouseholdListText.norm(it.text.value) in added }.takeIf { it >= 0 }

    /** The room (px) the sheet's message needs under the list with [gapPx] above it; null without a message or with the page off. */
    fun messageRoomPx(pageOn: Boolean, messagePx: Int, gapPx: Int): Int? = if (pageOn && messagePx > 0) messagePx + gapPx else null

    fun label(count: Int): String = when (count) { 0 -> "Add"; 1 -> "Add 1 item"; else -> "Add $count items" }
  }
}

/** What was just added can stand below what is in sight: the list moves there, once. [rowTop]: where a row begins, in pixels. */
@Composable
internal fun ShowAddedItems(before: HouseholdListBefore, list: HouseholdListState, scroll: ScrollState, rowTop: (Int) -> Int) {
  LaunchedEffect(before.added, list) {
    val first = HouseholdListBefore.firstAdded(list, before.added) ?: return@LaunchedEffect
    repeat(2) { withFrameNanos { } } // the list and the message have their heights
    // A finger that scrolls meanwhile wins. It was offered all the same: no jump later, when the list syncs.
    try { scroll.scrollTo(rowTop(first)) } finally { before.shownAdded() }
  }
}

/** Held by the sheet, in one place for all layouts. */
@Composable
internal fun rememberHouseholdListBefore(): HouseholdListBefore {
  val open = rememberSaveable { mutableStateOf(false) }
  val picked = rememberSaveable { mutableStateOf("") }
  return remember(open, picked) { HouseholdListBefore(open, picked) }
}

/** Touch what is needed again, then add it all at once; the sheet's message has one Undo for all. */
@Composable
internal fun ColumnScope.HouseholdListBeforePage(view: HouseholdListView, toast: HouseholdListToast, before: HouseholdListBefore) {
  val context = LocalContext.current
  val palette = LocalApprovedPalette.current
  val entries = remember(view.list) { HouseholdListBefore.entries(view.list) }
  val keys = before.keys
  val chosen = before.chosen(entries)
  BackHandler(onBack = before::close)
  Row(Modifier.fillMaxWidth().heightIn(min = 76.dp), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    RoundIconButton("back", "Back", before::close)
    Text("Used before", color = palette.text, fontSize = 40.sp, lineHeight = 48.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    ApprovedHomePrimaryButton(HouseholdListBefore.label(chosen.size), Modifier.heightIn(min = 64.dp), enabled = chosen.isNotEmpty()) {
      // A second tap before the page is gone would put its own message over the Undo.
      if (before.open) {
        // Refused (no room): the page and the choice stay.
        val id = context.runListCommand(toast) { c, s, now -> c.addPicked(s, chosen, now) }
        if (id != null) before.closeAdded()
      }
    }
  }
  if (entries.isEmpty()) {
    Text("Nothing here right now. What you tick or remove can be picked here again.", color = palette.secondary,
        fontSize = 24.sp, lineHeight = 32.sp, modifier = Modifier.padding(top = 32.dp))
    return
  }
  // Room at the end, so the sheet's message never covers the last row for good.
  LazyVerticalGrid(GridCells.Fixed(if (currentLayoutClass().compactPortrait) 1 else 2),
      Modifier.fillMaxWidth().weight(1f).padding(top = 24.dp), contentPadding = PaddingValues(bottom = 112.dp),
      horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    items(entries, key = { it.key }) { entry -> BeforeRow(entry.name, entry.key in keys) { before.toggle(entry.key) } }
  }
}

@Composable
private fun BeforeRow(name: String, on: Boolean, onToggle: () -> Unit) {
  val palette = LocalApprovedPalette.current
  Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).clip(RoundedCornerShape(24.dp)).background(palette.surface2)
      .tvFocusableRow(role = null, onClick = onToggle)
      .semantics { role = Role.Checkbox; toggleableState = ToggleableState(on) }
      .padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    HouseholdCheckbox(on, size = 48.dp)
    Text(name, color = palette.text, fontSize = 28.sp, lineHeight = 34.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f))
  }
}
