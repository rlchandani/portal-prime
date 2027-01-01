/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Next song" on Home's chip, run through the engine's reducer. */
class MusicV3ChipNextTest {
  private fun run(from: YtEngineState, vararg actions: YtAction): Pair<YtEngineState, List<YtEffect>> {
    var state = from
    val effects = ArrayList<YtEffect>()
    for (action in actions) YtEngineReducer.reduce(state, action).let { state = it.state; effects += it.effects }
    return state to effects.filterNot { it == YtEffect.Persist }
  }

  private val playing = run(YtEngineState(status = YtPlayerStatus.UNSTARTED, foreground = true),
      YtAction.PlayNow((1..2).map(::ytTrack), 0, "Mix"), YtPlayerEvent.StateChanged(YtPlayerStatus.PLAYING)).first
  private val paused = run(playing, YtAction.Pause, YtPlayerEvent.StateChanged(YtPlayerStatus.PAUSED)).first
  private val second = ytTrack(2).videoId

  private fun next(from: YtEngineState) = run(from, *musicV3ChipNext(from).toTypedArray())

  @Test fun withThePlayerHiddenTheNextSongPlaysOnceItIsBackOnScreen() {
    val hidden = run(paused, YtAction.Foreground(false)).first
    val (waiting, cued) = next(hidden)
    assertEquals(listOf(YtEffect.Cue(second, 0)), cued)
    assertTrue("Home's card comes back for it", MusicTileCloseRules.playRequested(waiting))
    val (shown, started) = run(waiting, YtAction.Foreground(true))
    assertEquals(listOf(YtEffect.Play), started)
    assertTrue(shown.wantsPlay)
  }

  @Test fun afterARestartTheNextSongIsLoadedToPlay() {
    val restored = run(YtEngineState(), YtAction.Restore(ytQueueOf(2), 42_000)).first
    val (_, effects) = run(next(restored).first, YtAction.Foreground(true), YtPlayerEvent.Ready)
    assertEquals(listOf(YtEffect.Load(second, 0)), effects)
  }

  @Test fun onScreenItPlaysAtOnceAndOnlyOnce() {
    for (from in listOf(playing, paused)) assertEquals(listOf(YtEffect.Load(second, 0)), next(from).second)
  }

  @Test fun atTheLastSongThereIsNothingToOffer() {
    val last = next(playing).first
    assertTrue(MusicV3ChipSlice.of(playing).hasNext)
    assertFalse(MusicV3ChipSlice.of(last).hasNext)
    assertEquals("and the last song isn't started again", emptyList<YtAction>(), musicV3ChipNext(last.copy(foreground = false)))
  }
}
