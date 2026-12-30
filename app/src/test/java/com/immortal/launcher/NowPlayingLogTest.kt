/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.stubbing.Answer

/** The log says that something plays, never what. */
class NowPlayingLogTest {
  @Test fun theLogNamesNeitherTheSongNorTheArtistNorTheCover() {
    val previous = NowPlayingHub.current
    val lines = mutableListOf<String>()
    Mockito.mockStatic(Log::class.java, Answer<Any?> { call ->
      lines += call.arguments.joinToString(" ")
      0
    }).use {
      try {
        NowPlayingHub.publish(NowPlayingState(PlaybackState.PLAYING, title = "Secret song", artist = "Secret artist",
            album = "Secret album", artUrl = "https://covers.example/secret.jpg"))
        NowPlayingHub.publish(NowPlayingState(PlaybackState.PAUSED, title = "Secret song"))
        NowPlayingHub.publish(null)
        assertEquals(3, lines.size)
        assertTrue(lines.toString(), lines.none { "secret" in it.lowercase() })
        assertTrue(lines.toString(), "PLAYING" in lines[0] && "cover=true" in lines[0])
        assertTrue(lines.toString(), "PAUSED" in lines[1] && "cover=false" in lines[1])
      } finally { NowPlayingHub.publish(previous) }
    }
  }
}
