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

  /** Only a device can show the scrolling itself; here, that both menus in Music ask for it. */
  @Test fun bothMenusInMusicAreShown() {
    fun body(file: String, name: String): String {
      val path = "src/main/java/com/immortal/launcher/$file"
      return listOf(File(path), File("app/$path")).first { it.isFile }.readText().substringAfter("fun $name(").substringBefore("\n}\n")
    }
    assertTrue("songs", "Column(Modifier.shownWhenOpened().widthIn(min = MENU_MIN_WIDTH.dp)" in body("MusicV3TrackRow.kt", "RowMenu"))
    assertTrue("playlists", "Column(Modifier.shownWhenOpened().fillMaxWidth().padding(top = 10.dp)" in
        body("MusicV3PlaylistsTab.kt", "PlaylistTile").substringAfter("below = "))
  }
}
