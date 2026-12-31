/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import com.immortal.launcher.youtube.YtTrack as YtDataTrack

/** Play and Shuffle in the heading of Recently played. */
class RecentPlayAllTest {
  private data class Started(val ids: List<String>, val label: String, val shuffle: Boolean)

  private val started = mutableListOf<Started>()
  private val playAll = { list: List<YtDataTrack>, label: String, shuffle: Boolean ->
    started += Started(list.map { it.videoId }, label, shuffle)
  }

  private fun id(n: Int) = "vid" + n.toString().padStart(8, '0')
  private fun play(n: Int, at: Long) = MusicPlay(id(n), "Song $n", "Artist $n", "", at, "Kitchen")
  private fun buttons(listing: List<MusicPlay>, on: Boolean = true) = RecentPlayAll.buttons(on, listing, playAll)

  @Test fun offOrNothingPlayedShowsNoButtons() {
    assertTrue(buttons(listOf(play(1, 1_000)), on = false).isEmpty())
    assertTrue(buttons(emptyList()).isEmpty())
  }

  @Test fun theSamePairAsOnAPlaylistFromOneSongOn() {
    val pair = buttons(listOf(play(1, 1_000)))
    assertEquals(listOf("Play", "Shuffle"), pair.map { it.label })
    assertEquals(listOf(MusicPillStyle.SOLID, MusicPillStyle.QUIET), pair.map { it.style })
    assertEquals(listOf(MusicV3Glyph.PLAY, MusicV3Glyph.SHUFFLE), pair.map { it.glyph })
    assertTrue("nothing starts by itself", started.isEmpty())
  }

  @Test fun eachButtonStartsTheWholeListInTheOrderShown() {
    val listing = MusicHistory.listing((1..MusicHistory.MAX_ENTRIES).map { play(it, it * 1_000L) })
    val shown = (MusicHistory.MAX_ENTRIES downTo 1).map { id(it) }
    buttons(listing).forEach { it.run() }
    assertEquals(listOf(Started(shown, "Recently played", false), Started(shown, "Recently played", true)), started)
  }

  @Test fun aSongPlayedTwiceIsStartedOnce() {
    buttons(MusicHistory.listing(listOf(play(1, 1_000), play(2, 2_000), play(1, 9_000_000)))).first().run()
    assertEquals(listOf(id(1), id(2)), started.single().ids)
  }

  /** While the list plays, each song moves to the top of the history; what was started keeps its order. */
  @Test fun theStartedListDoesNotFollowTheHistory() {
    val handed = mutableListOf<List<YtDataTrack>>()
    var history = listOf(play(3, 3_000), play(2, 2_000), play(1, 1_000))
    RecentPlayAll.buttons(true, MusicHistory.listing(history)) { list, _, _ -> handed.add(list) }.first().run()
    for (n in listOf(3, 2, 1)) history = MusicHistory.record(history, play(n, 10_000_000L * (4 - n)))
    assertEquals("the history did turn round", listOf(id(1), id(2), id(3)), MusicHistory.listing(history).map { it.videoId })
    assertEquals(listOf(id(3), id(2), id(1)), handed.single().map { it.videoId })
  }

  @Test fun theButtonsGoUnderTheTitleOnTheUprightMiniAndFitThere() {
    val pair = buttons(listOf(play(1, 1_000)))
    fun beside(width: Double, dims: MusicStageDims, scale: Float) = MusicPillFit.actionsBeside(width,
        MusicPillFit.headingWidth(MUSIC_RECENT_LABEL, dims, scale) + 16, 110.0, RecentPlayAll.widths(pair, dims, scale), 12.0)
    for (scale in listOf(1f, 1.15f, 1.3f)) {
      assertFalse("upright at $scale", beside(728.0, MusicStageDims.COMPACT, scale))
      assertTrue("their own row at $scale",
          CompactRowFit.fits(RecentPlayAll.widths(pair, MusicStageDims.COMPACT, scale), 12.0, 728.0))
      assertTrue("turned at $scale", beside(1208.0, MusicStageDims.COMPACT, scale))
      assertTrue("Portal+ at $scale", beside(1380.0, MusicStageDims.LARGE, scale))
    }
  }

  @Test fun itIsOffUntilSomebodyTurnsItOn() {
    val context = PrefsPortal().context
    assertFalse(RecentPlayAllConfig.load(context).enabled)
    RecentPlayAllConfig.setEnabled(context, true)
    assertTrue(RecentPlayAllConfig.load(context).enabled)
    RecentPlayAllConfig.setEnabled(context, false)
    assertFalse(RecentPlayAllConfig.load(context).enabled)
  }

  /** Known only after the rows, the buttons would push the songs down under a finger. */
  @Test fun theSwitchIsReadBeforeTheFirstRows() {
    val context = PrefsPortal().context
    var rowsLoaded = 0
    RecentPlayAllConfig.loadBefore(context) {
      Mockito.verify(context).getSharedPreferences(RecentPlayAllConfig.PREFS, Context.MODE_PRIVATE)
      rowsLoaded++
    }
    assertEquals(1, rowsLoaded)
    assertTrue("the start-up load goes through it",
        "RecentPlayAllConfig.loadBefore(checkNotNull(app)) { store.load() }" in source("MusicHistoryFeature.kt"))
  }

  private fun source(name: String) = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
      .resolve("com/immortal/launcher/$name").readText()

  /** The tab is Compose, so that it asks the switch and plays through the checked path is read from its source. */
  @Test fun theTabAsksTheSwitchAndPlaysLikeAPlaylist() {
    val tab = source("MusicV3RecentTab.kt")
    assertTrue("RecentPlayAll.buttons(playAllOn, listing, actions::playAll)" in tab)
    assertTrue("val playAllOn by rememberPreferenceSnapshot(RecentPlayAllConfig.PREFS)" in tab)
    assertTrue("onClick = button.run" in tab)
  }
}
