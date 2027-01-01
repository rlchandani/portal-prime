/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Removed · Undo" under Up next: nothing moves under a finger when it goes, and Undo shows Now playing again. */
class MusicQueueMessageRoomTest {
  private class FakeList : QueueListPlace {
    override var height by mutableIntStateOf(ROOM)
    override var at = 0 to 0
    override var scrolling by mutableStateOf(false)
    var fingerDown = false
    var tops = 0

    override suspend fun moveBy(px: Float) {
      if (fingerDown) throw CancellationException("Mutation interrupted") // what Compose throws then
      scrolling = true // as Compose says for every scroll, also the list's own
      withFrameNanos { }
      at = at.first to at.second + px.toInt()
      scrolling = false
    }

    override fun toTop() { tops++; at = 0 to 0 }
  }

  private val room = QueueMessageRoom()
  private val list = FakeList()

  private fun upNext(keepNext: Boolean = true, test: suspend (suspend () -> Unit) -> Unit) =
      HomeComposition().run({ FollowQueueMessage(room, list, keepNext) }) { settle -> settle(); test(settle) }

  /** The message appears, as the page lays it out: the list gets lower by what it takes. */
  private suspend fun messageAppears(settle: suspend () -> Unit) {
    room.messageUp()
    list.height = ROOM - MESSAGE
    room.sized(MESSAGE)
    settle()
  }

  private suspend fun messageExpires(settle: suspend () -> Unit) {
    room.messageGone()
    list.height = ROOM - room.kept
    settle()
  }

  @Test fun theListMovesUpWithTheMessageAndNothingMovesWhenItGoes() = upNext { settle ->
    messageAppears(settle)
    assertEquals("the next song stays in sight", 0 to MESSAGE, list.at)
    messageExpires(settle)
    assertEquals("its space stays", MESSAGE, room.kept)
    assertEquals("so every song stays where it is", 0 to MESSAGE, list.at)
    assertEquals(0, list.tops)
  }

  @Test fun whoeverScrollsGetsTheSpaceBack() = upNext { settle ->
    messageAppears(settle)
    messageExpires(settle)
    list.scrolling = true // a finger, a remote or a screen reader
    settle()
    assertEquals(0, room.kept)
    assertEquals("whoever scrolls moves the list, nobody else", 0, list.tops)
  }

  @Test fun scrollingUnderTheMessageDoesNotTakeItsSpace() = upNext { settle ->
    messageAppears(settle)
    list.scrolling = true
    settle()
    assertEquals(MESSAGE, room.kept)
    messageExpires(settle)
    assertEquals("the finger may still be there", MESSAGE, room.kept)
    list.scrolling = false
    settle()
    assertEquals("nor when it leaves", MESSAGE, room.kept)
    list.scrolling = true
    settle()
    assertEquals("the next scroll", 0, room.kept)
  }

  @Test fun undoBringsNowPlayingBack() = upNext { settle ->
    messageAppears(settle)
    room.undone()
    room.sized(MESSAGE) // laid out once more before it goes
    messageExpires(settle)
    assertEquals(1, list.tops)
    assertEquals(0 to 0, list.at)
    assertEquals(0, room.kept)
  }

  @Test fun undoLeavesAListAloneThatSomebodyScrolled() = upNext { settle ->
    messageAppears(settle)
    list.at = 3 to 10
    room.undone()
    settle()
    assertEquals(0, list.tops)
    assertEquals(3 to 10, list.at)
    assertEquals(MESSAGE, room.kept)
  }

  @Test fun theNextMessageFindsItsSpaceAndUndoStillReachesTheTop() = upNext { settle ->
    messageAppears(settle)
    messageExpires(settle)
    messageAppears(settle)
    assertEquals("moved once", 0 to MESSAGE, list.at)
    room.undone()
    settle()
    assertEquals(0 to 0, list.at)
  }

  @Test fun aFingerThatStopsTheMovementDoesNotEndTheWatch() = upNext { settle ->
    list.fingerDown = true
    messageAppears(settle)
    assertEquals(0 to 0, list.at)
    list.fingerDown = false
    list.height = ROOM
    settle()
    messageAppears(settle)
    assertEquals("the next time it moves again", 0 to MESSAGE, list.at)
  }

  @Test fun whereMoreSongsAreInSightTheListStaysAndKeepsTheSpaceToo() = upNext(keepNext = false) { settle ->
    messageAppears(settle)
    messageExpires(settle)
    assertEquals(0 to 0, list.at)
    assertEquals("a list at its end would slide down", MESSAGE, room.kept)
  }

  @Test fun anEmptyQueueKeepsNoSpace() {
    var songs by mutableStateOf(true)
    HomeComposition().run({ if (songs) FollowQueueMessage(room, list, keepNext = true) }) { settle ->
      settle()
      messageAppears(settle)
      songs = false
      settle()
      assertEquals(0, room.kept)
    }
  }

  private companion object {
    const val ROOM = 352
    const val MESSAGE = 100
  }
}
