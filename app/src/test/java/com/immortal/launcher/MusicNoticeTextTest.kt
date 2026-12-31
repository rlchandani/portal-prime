/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** What the music card tells a person when it can't use the server. */
class MusicNoticeTextTest {
  @Test fun anIncompatibleServerSaysWhatToDo() {
    val notice = musicNoticeText(MusicPlayerSnapshot(
        connection = MusicConnection.INCOMPATIBLE, sourceId = "ma:family"))
    assertEquals("Music server is incompatible" to
        "Update Hearthpane or Music Assistant, then close and reopen music.", notice)
  }

  @Test fun aTooLongQueueDoesNotAskForAnUpdate() {
    val notice = musicNoticeText(MusicPlayerSnapshot(connection = MusicConnection.INCOMPATIBLE,
        sourceId = "ma:family", problem = MUSIC_QUEUE_TOO_LARGE))
    assertEquals("The music queue is too long" to
        "Make the queue shorter in Music Assistant, then close and reopen music.", notice)
  }

  @Test fun anotherTooLargeAnswerDoesNotBlameTheQueue() {
    val notice = musicNoticeText(MusicPlayerSnapshot(connection = MusicConnection.INCOMPATIBLE,
        sourceId = "ma:family", problem = MUSIC_REPLY_TOO_LARGE))
    assertEquals("Music is unavailable" to
        "Close and reopen music. If this comes back, restart Music Assistant.", notice)
  }
}
