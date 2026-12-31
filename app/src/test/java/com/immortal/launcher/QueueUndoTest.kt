/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Undo after "Remove from queue": the song returns to its place and nothing starts or stops because of it. */
class QueueUndoTest {
  private fun YtQueue.songs() = entries.map { it.track.title.removePrefix("Song ").toInt() }
  private fun YtQueue.ids() = entries.map { it.id }
  private fun YtQueue.idOf(song: Int) = entries.first { it.track.title == "Song $song" }.id
  private fun YtQueue.playing() = current?.track?.title
  private fun YtQueue.taken(id: Long) = removal(id, 0L)!!

  private fun reduce(s: YtEngineState, vararg actions: YtAction): YtStep =
      actions.fold(YtStep(s)) { step, a -> YtEngineReducer.reduce(step.state, a) }

  private fun playing(count: Int = 4, start: Int = 0) = YtEngineState(status = YtPlayerStatus.PLAYING, foreground = true,
      wantsPlay = true, positionMs = 30_000L, queue = ytQueueOf(count, start))

  @Test fun firstMiddleAndLastReturnToTheirPlaceWithTheirNumber() {
    val q = ytQueueOf(5, start = 1)
    for (id in q.ids().filter { it != q.current?.id }) assertEquals(q, q.remove(id).putBack(q.taken(id)))
  }

  @Test fun thePlayingOneReturnsRightBehindTheOneThatPlaysNow() {
    val q = ytQueueOf(3, start = 1)
    val back = q.remove(q.idOf(2)).putBack(q.taken(q.idOf(2)))
    assertEquals(listOf(1, 3, 2), back.songs())
    assertEquals("Song 3", back.playing())
    val last = ytQueueOf(3, start = 2)
    val lastBack = last.remove(last.idOf(3)).putBack(last.taken(last.idOf(3)))
    assertEquals(listOf(1, 2, 3), lastBack.songs())
    assertEquals("Song 2", lastBack.playing())
  }

  @Test fun shuffledItReturnsInBothOrders() {
    val s = ytQueueOf(6, start = 2).shuffled(3L)
    for (id in s.ids().filter { it != s.current?.id }) assertEquals(s, s.remove(id).putBack(s.taken(id)))
    val current = s.current!!.id
    val back = s.remove(current).putBack(s.taken(current))
    assertEquals("the next one plays on", s.entries[1].id, back.current?.id)
    assertEquals(listOf(s.entries[1].id, current) + s.ids().drop(2), back.ids())
  }

  @Test fun shuffledAndPassedMeanwhileItComesNextInBothOrders() {
    val s = ytQueueOf(6, start = 2).shuffled(3L)
    val id = s.entries[1].id
    val now = s.remove(id).next()!!
    val back = now.putBack(s.taken(id))
    assertEquals(now.current?.id, back.current?.id)
    assertEquals(id, back.entries[back.currentIndex + 1].id)
    val off = back.unshuffled()
    assertEquals(now.current?.id, off.current?.id)
    assertEquals("after shuffle off too", id, off.entries[off.currentIndex + 1].id)
  }

  @Test fun onePlayedBeforeKeepsItsPlace() {
    val q = ytQueueOf(4, start = 2)
    val back = q.remove(q.idOf(2)).putBack(q.taken(q.idOf(2)))
    assertEquals(q, back)
  }

  @Test fun shuffleSwitchedInBetweenKeepsTheOldOrder() {
    val q = ytQueueOf(6, start = 2)
    val s = q.shuffled(3L)
    for (id in q.ids().filter { it != q.current?.id }) {
      val off = s.remove(id).unshuffled().putBack(s.taken(id))
      assertEquals(q.current?.id, off.current?.id)
      // It was still to come in the shuffled order; its place in the old one may lie before the current song.
      if (q.ids().indexOf(id) > q.currentIndex) assertEquals("switched off", q, off)
      else assertEquals("still to come", id, off.entries[off.currentIndex + 1].id)
      val on = q.remove(id).shuffled(9L).putBack(q.taken(id))
      assertEquals(q.current?.id, on.current?.id)
      assertEquals("switched on, then off", q, on.unshuffled())
    }
  }

  @Test fun aChangedQueueTakesItBesideItsNeighbourElseAtTheEnd() {
    val q = ytQueueOf(5)
    val three = q.taken(q.idOf(3))
    val without = q.remove(q.idOf(3))
    assertEquals("the neighbour moved", listOf(1, 4, 5, 2, 3), without.move(1, 3).putBack(three).songs())
    assertEquals("the one before is gone", listOf(1, 3, 4, 5), without.remove(q.idOf(2)).putBack(three).songs())
    assertEquals("both are gone", listOf(1, 5, 9, 3),
        without.remove(q.idOf(2)).remove(q.idOf(4)).addToEnd(ytTrack(9)).putBack(three).songs())
    assertSame("already there", q, q.putBack(three))
  }

  @Test fun savedAndReadAgainItIsTheSameQueue() {
    val s = ytQueueOf(5, start = 1).shuffled(4L)
    val back = s.remove(s.ids()[2]).putBack(s.taken(s.ids()[2]))
    assertEquals(back, YtQueueCodec.decode(YtQueueCodec.encode(back, 0L))?.queue)
  }

  @Test fun undoOnlySavesAndLeavesThePlayerAlone() {
    val s = playing()
    val gone = reduce(s, YtAction.Remove(s.queue.idOf(3), undoAtMs = 100L))
    assertEquals(listOf(1, 2, 4), gone.state.queue.songs())
    val undone = reduce(gone.state, YtAction.UndoRemove(s.queue.idOf(3)))
    assertEquals(listOf(YtEffect.Persist), undone.effects)
    assertEquals(s, undone.state)
    assertEquals("a second tap", YtStep(s), reduce(undone.state, YtAction.UndoRemove(s.queue.idOf(3))))
  }

  @Test fun pausedStaysPaused() {
    val s = playing().copy(status = YtPlayerStatus.PAUSED, wantsPlay = false)
    val id = s.queue.idOf(2)
    val undone = reduce(s, YtAction.Remove(id, 100L), YtAction.UndoRemove(id))
    assertEquals(listOf(YtEffect.Persist), undone.effects)
    assertEquals(s, undone.state)
  }

  @Test fun theNextSongBeganMeanwhile() {
    val s = playing()
    val two = s.queue.idOf(2)
    val next = reduce(s, YtAction.Remove(two, 100L), YtAction.Next).state
    assertEquals("Song 3", next.queue.playing())
    val undone = reduce(next, YtAction.UndoRemove(two))
    assertEquals("next in Up next", listOf(1, 3, 2, 4), undone.state.queue.songs())
    assertEquals("Song 3", undone.state.queue.playing())
    assertEquals(listOf(YtEffect.Persist), undone.effects)
    assertEquals(next.wantsPlay, undone.state.wantsPlay)
  }

  @Test fun undoAfterThePlayingOneWasRemovedDoesNotJumpBack() {
    val s = playing(start = 1)
    val two = s.queue.idOf(2)
    val undone = reduce(s, YtAction.Remove(two, 100L), YtAction.UndoRemove(two))
    assertEquals("Song 3", undone.state.queue.playing())
    assertEquals(listOf(1, 3, 2, 4), undone.state.queue.songs())
    assertEquals(listOf(YtEffect.Persist), undone.effects)
  }

  @Test fun theOnlySongReturnsWithoutStarting() {
    val s = playing(count = 1)
    val one = s.queue.idOf(1)
    val undone = reduce(s, YtAction.Remove(one, 100L), YtAction.UndoRemove(one))
    assertEquals(s.queue, undone.state.queue)
    assertFalse(undone.state.wantsPlay)
    assertEquals(listOf(YtEffect.Cue(ytTrack(1).videoId, 0L), YtEffect.Persist), undone.effects)
  }

  @Test fun twoRemovedQuicklyUndoBelongsToTheLast() {
    val s = playing()
    val two = s.queue.idOf(2)
    val three = s.queue.idOf(3)
    val gone = reduce(s, YtAction.Remove(two, 100L), YtAction.Remove(three, 300L)).state
    assertEquals(three, gone.removed?.entry?.id)
    assertEquals("a late tap on the first", gone, reduce(gone, YtAction.UndoRemove(two)).state)
    assertEquals("nor does its time end the second's", gone, reduce(gone, YtAction.ForgetRemoved(two)).state)
    assertEquals(listOf(1, 3, 4), reduce(gone, YtAction.UndoRemove(three)).state.queue.songs())
  }

  @Test fun aNewQueueHasNoUndo() {
    val s = playing()
    val gone = reduce(s, YtAction.Remove(s.queue.idOf(2), 100L)).state
    assertNotNull(gone.removed)
    val newQueues = listOf(YtAction.PlayNow(listOf(ytTrack(9)), 0, "Mix"), YtAction.Adopt(ytQueueOf(3), 0L), YtAction.Clear)
    for (a in newQueues) assertNull("$a", reduce(gone, a).state.removed)
    val later = listOf(YtAction.AddToEnd(ytTrack(9)), YtAction.Next, YtAction.Pause, YtAction.SetShuffle(true, 1L))
    for (a in later) assertNotNull("$a", reduce(gone, a).state.removed)
  }

  @Test fun withoutTheSwitchNothingIsKept() {
    val s = playing()
    assertNull(reduce(s, YtAction.Remove(s.queue.idOf(2))).state.removed)
  }

  @Test fun itIsOfferedForSixSeconds() {
    val s = playing()
    val gone = reduce(s, YtAction.Remove(s.queue.idOf(2), undoAtMs = 1_000L)).state
    assertEquals(6_000L, gone.removed!!.leftMs(1_000L))
    assertEquals(0L, gone.removed!!.leftMs(7_000L))
    assertNull(reduce(gone, YtAction.ForgetRemoved(s.queue.idOf(2))).state.removed)
  }

  @Test fun offUntilSomebodyTurnsItOn() {
    val context = PrefsPortal().context
    assertFalse(QueueUndoConfig.load(context).enabled)
    QueueUndoConfig.setEnabled(context, true)
    assertTrue(QueueUndoConfig.load(context).enabled)
  }
}
