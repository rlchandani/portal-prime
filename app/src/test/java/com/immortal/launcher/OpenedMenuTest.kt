/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import java.io.File
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A menu that opens under its row is brought into sight once, and the list is left alone otherwise. */
class OpenedMenuTest {
  private var open by mutableStateOf(false)
  private var ticks by mutableStateOf(0)
  private var shown = 0

  private fun list(show: suspend () -> Unit, test: suspend (suspend () -> Unit) -> Unit) = HomeComposition().run({
    ticks // the row is drawn anew
    if (open) ShowOpened(show)
  }) { settle -> settle(); test(settle) }

  @Test fun openingShowsTheMenuOnce() = list({ shown++ }) { settle ->
    assertEquals("closed", 0, shown)
    open = true
    settle()
    assertEquals(1, shown)
    ticks++
    settle()
    assertEquals("the list isn't pulled back to it", 1, shown)
  }

  @Test fun closingMovesNothingAndTheNextOpeningShowsItAgain() = list({ shown++ }) { settle ->
    open = true
    settle()
    open = false
    settle()
    assertEquals(1, shown)
    open = true
    settle()
    assertEquals(2, shown)
  }

  @Test fun aFingerThatScrollsMeanwhileWins() = list({ shown++; throw CancellationException("Mutation interrupted") }) { settle ->
    open = true
    settle()
    ticks++
    settle()
    assertEquals("not tried again", 1, shown)
  }

  @Test fun aHeadingIsShownAfterEachTapThatOpensItAndNotBefore() {
    var openings by mutableStateOf(0)
    HomeComposition().run({ ticks; ShowOpened(openings) { shown++ } }) { settle ->
      settle()
      assertEquals("open from the start or by itself", 0, shown)
      openings++
      settle()
      assertEquals(1, shown)
      ticks++ // also what closing it does
      settle()
      assertEquals(1, shown)
      openings++
      settle()
      assertEquals(2, shown)
    }
  }

  /** "Done" was opened once, then cleared; the next ticked item brings its heading back. */
  @Test fun aHeadingThatComesBackMovesNothingUntilItIsOpenedAgain() {
    var openings by mutableStateOf(0)
    var there by mutableStateOf(true)
    HomeComposition().run({ if (there) ShowOpened(openings) { shown++ } }) { settle ->
      settle()
      openings++
      settle()
      assertEquals(1, shown)
      there = false
      settle()
      there = true
      settle()
      assertEquals("nobody touched it", 1, shown)
      openings++
      settle()
      assertEquals(2, shown)
    }
  }

  @Test fun theHeadingAndTheFirstEntriesAreAskedFor() =
      assertEquals(Rect(0f, 0f, 1f, 250f), openedStart(ownPx = 90, belowPx = 160f))

  @Test fun theSensorGroupsAndMoreSensorsAreShownAfterATap() {
    val groups = body("ControlCenterSecuritySensors.kt", "SectionRows")
    assertTrue("Modifier.startShownWhenOpened(openings, ENTRY * minOf(sec.items.size, FIRST_ENTRIES))" in groups)
    assertTrue("    if (!isOpen) openings++\n    toggle(sec.group)\n" in groups)
    val card = body("ControlCenterSecuritySensors.kt", "CcSecuritySensors")
    assertTrue("Modifier.startShownWhenOpened(moreOpenings, ENTRY * minOf(card.more.size, FIRST_ENTRIES))" in card)
    assertTrue("        if (!moreOpen) moreOpenings++\n        moreOpen = !moreOpen\n" in card)
    listOf("GroupRow", "MoreRow").forEach {
      assertTrue(it, "  Row(modifier.fillMaxWidth()" in body("ControlCenterSecuritySensors.kt", it))
    }
  }

  @Test fun doneInTheHouseholdListIsShownAfterATap() {
    val list = body("HouseholdListColumns.kt", "ListSections")
    assertTrue("val firstDone = ROW * minOf(HouseholdListWindow.rowCount(done.size, cols), 2)" in list)
    assertTrue("Row(Modifier.startShownWhenOpened(doneOpenings, firstDone).fillMaxWidth()" in list)
    assertTrue("      if (!doneOpen) doneOpenings++\n      doneOpen = !doneOpen\n" in list)
  }

  /** Only a device can show the scrolling itself; here, that both menus in Music ask for it. */
  @Test fun bothMenusInMusicAreShown() {
    assertTrue("songs", "Column(Modifier.shownWhenOpened().widthIn(min = MENU_MIN_WIDTH.dp)" in body("MusicV3TrackRow.kt", "RowMenu"))
    assertTrue("playlists", "Column(Modifier.shownWhenOpened().fillMaxWidth().padding(top = 10.dp)" in
        body("MusicV3PlaylistsTab.kt", "PlaylistTile").substringAfter("below = "))
  }

  /** As wide as a cover, "Hide from Portal" lost its last word. */
  @Test fun theButtonsUnderAPlaylistWrapTheirWords() {
    val menu = body("MusicV3PlaylistsTab.kt", "PlaylistTile").substringAfter("below = ")
    assertEquals("both", 2, Regex("MusicStagePill\\(.*narrow = true\\) \\{").findAll(menu).count())
    assertEquals("and no other", 2, Regex("MusicStagePill\\(").findAll(menu).count())
    assertTrue("maxLines = if (narrow) Int.MAX_VALUE else 1" in body("MusicStageKit.kt", "MusicStagePill"))
  }

  private fun body(file: String, name: String): String {
    val path = "src/main/java/com/immortal/launcher/$file"
    return listOf(File(path), File("app/$path")).first { it.isFile }.readText().substringAfter("fun $name(").substringBefore("\n}\n")
  }
}
