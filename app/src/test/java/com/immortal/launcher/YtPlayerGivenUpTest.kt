/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The YouTube player was given up: somebody asking for music gets a new one, and nothing else does. */
class YtPlayerGivenUpTest {
  private fun reduce(s: YtEngineState, vararg actions: YtAction): YtStep =
      actions.fold(YtStep(s)) { step, action -> YtEngineReducer.reduce(step.state, action) }

  private fun id(n: Int) = ytTrack(n).videoId

  /** Track 2 of 3 was at 42 seconds, on screen, when the player died for the last time. */
  private val gone = reduce(YtEngineState(status = YtPlayerStatus.PLAYING, foreground = true, wantsPlay = true,
      queue = ytQueueOf(3, start = 1), positionMs = 42_000), YtAction.PlayerLost, YtPlayerEvent.ApiUnavailable).state

  private fun YtStep.newPlayers() = effects.count { it == YtEffect.NewPlayer }

  @Test fun playGetsANewPlayerThatGoesOnWhereItWas() {
    val asked = reduce(gone, YtAction.Play)
    assertEquals(1, asked.newPlayers())
    assertNull("the message goes", asked.state.halt)
    assertEquals("one is on its way", 0, reduce(asked.state, YtAction.Play).newPlayers())
    val ready = reduce(asked.state, YtPlayerEvent.Ready)
    assertEquals(listOf(YtEffect.Load(id(2), 42_000)), ready.effects)
  }

  @Test fun eachTapBuildsOnePlayerHoweverQuicklyItDies() {
    val limit = YouTubeRebuildLimit()
    var now = 0L
    /** As the host does it: the player was ready and died; what the engine then has, and whether it is built again. */
    fun dies(s: YtEngineState): Pair<YtEngineState, Boolean> {
      now += 2_000; limit.ready(now); now += 500
      val again = limit.mayRebuild(now)
      val lost = reduce(s, YtPlayerEvent.Ready, YtAction.PlayerLost).state
      return (if (again) lost else reduce(lost, YtPlayerEvent.ApiUnavailable).state) to again
    }
    var state = gone.copy(playerGone = false, halt = null)
    repeat(YouTubeRebuildLimit.MAX_REBUILDS) { dies(state).let { (s, again) -> state = s; assertTrue(again) } }
    dies(state).let { (s, again) -> state = s; assertFalse("given up", again) }
    repeat(2) {
      val asked = reduce(state, YtAction.Play)
      assertEquals("one for the tap", 1, asked.newPlayers())
      dies(asked.state).let { (s, again) -> state = s; assertFalse("none by itself", again) }
      assertEquals(YtHalt.PlayerUnavailable, state.halt)
    }
  }

  @Test fun soDoesChoosingASong() {
    val entry = gone.queue.entries[2].id
    val choices = listOf(YtAction.PlayNow(listOf(ytTrack(3)), 0, "Mix"), YtAction.PlayTrackNow(ytTrack(3), "Mix"),
        YtAction.Select(entry), YtAction.Next)
    for (choice in choices) {
      val asked = reduce(gone, choice)
      assertEquals("$choice", 1, asked.newPlayers())
      assertEquals("$choice", listOf(YtEffect.Load(id(3), 0)), reduce(asked.state, YtPlayerEvent.Ready).effects)
    }
    val empty = reduce(gone, YtAction.Clear).state
    assertEquals("into an empty queue", 1, reduce(empty, YtAction.PlayTrackNow(ytTrack(3), "Mix")).newPlayers())
  }

  @Test fun nothingElseDoesAndTheMessageStays() {
    val first = gone.queue.entries[0].id
    val current = gone.queue.entries[1].id
    val others = listOf(YtAction.Pause, YtAction.Remove(first), YtAction.Remove(current), YtAction.Move(0, 2),
        YtAction.SeekTo(5_000), YtAction.SetRepeat(YtRepeat.ALL), YtAction.PlayNext(ytTrack(9)),
        YtAction.Foreground(false), YtAction.Foreground(true), YtAction.Covered(true), YtAction.SizeChanged(true))
    for (other in others) {
      val step = reduce(gone, other)
      assertEquals("$other", 0, step.newPlayers())
      assertEquals("$other", YtHalt.PlayerUnavailable, step.state.halt)
      assertFalse("$other", step.state.wantsPlay)
      assertEquals("$other, then Play", 1,
          reduce(step.state, YtAction.Foreground(true), YtAction.Covered(false), YtAction.Play).newPlayers())
    }
  }

  @Test fun musicThatWouldGoOnByItselfAfterACardDoesNot() {
    val playing = YtEngineState(status = YtPlayerStatus.PLAYING, foreground = true, wantsPlay = true, queue = ytQueueOf(2))
    val covered = reduce(playing, YtAction.Covered(true), YtAction.PlayerLost, YtPlayerEvent.ApiUnavailable).state
    val open = reduce(covered, YtAction.Covered(false))
    assertEquals(0, open.newPlayers())
    assertEquals(YtHalt.PlayerUnavailable, open.state.halt)
    assertFalse(open.state.wantsPlay)
  }

  @Test fun aPhonesPlayWaitsForTheScreen() {
    val hidden = reduce(gone, YtAction.Foreground(false), YtAction.PlayWhenVisible)
    assertEquals("never out of sight", 0, hidden.newPlayers())
    assertEquals(1, reduce(hidden.state, YtAction.Foreground(true)).newPlayers())
  }

  @Test fun outOfSightNoTapGetsOne() {
    val hidden = reduce(gone, YtAction.Foreground(false)).state
    assertEquals(0, reduce(hidden, YtAction.Play).newPlayers())
  }

  @Test fun aPlayerThatWasLostButIsBeingRebuiltNeedsNoOther() {
    val lost = reduce(gone.copy(playerGone = false, halt = null), YtAction.PlayerLost).state
    assertEquals(0, reduce(lost, YtAction.Play).newPlayers())
    // The screen was away long enough for the whole player to be released: showing it makes one.
    assertEquals(0, reduce(gone, YtAction.PlayerLost, YtAction.Play).newPlayers())
    assertTrue(reduce(gone, YtAction.PlayerLost, YtAction.Play).state.wantsPlay)
  }
}
