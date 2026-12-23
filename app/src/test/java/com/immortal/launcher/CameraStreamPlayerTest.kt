/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.media.MediaPlayer
import android.widget.VideoView
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** Other apps' music waits exactly while a camera plays, and the camera never waits for them. */
class CameraStreamPlayerTest {
  private val log = mutableListOf<String>()
  private var prepared: MediaPlayer.OnPreparedListener? = null
  private var failed: MediaPlayer.OnErrorListener? = null
  private var foreground = true
  private val view: VideoView = Mockito.mock(VideoView::class.java).also { v ->
    Mockito.doAnswer { prepared = it.getArgument(0); null }.`when`(v).setOnPreparedListener(Mockito.any())
    Mockito.doAnswer { failed = it.getArgument(0); null }.`when`(v).setOnErrorListener(Mockito.any())
    Mockito.doAnswer { log += "start"; null }.`when`(v).start()
    Mockito.doAnswer { log += "stop"; null }.`when`(v).stopPlayback()
    Mockito.doAnswer { log += "connect"; null }.`when`(v).resume()
  }
  private var pauseOthers: () -> LowerOthers.Hold = { log += "pause others"; LowerOthers.Hold { log += "others play" } }
  private val player = CameraStreamPlayer(view, { pauseOthers() }, { foreground }, { log += "playing" }, { log += "failed" })

  private fun prepare() = prepared!!.onPrepared(Mockito.mock(MediaPlayer::class.java))
  private fun fail() = failed!!.onError(null, 0, 0)
  /** What happened since the last look. */
  private fun since() = log.toList().also { log.clear() }

  private fun playing() { player.open("rtsp://camera", 0); prepare(); log.clear() }

  @Test fun othersPauseOnlyOnceTheVideoHasStarted() {
    assertTrue(player.open("rtsp://camera", 0))
    assertEquals(listOf("stop"), since())
    prepare()
    assertEquals(listOf("playing", "start", "pause others"), since())
    assertFalse("a recomposition opens nothing", player.open("rtsp://camera", 0))
    prepare()
    assertEquals("asked for once", listOf("playing", "start"), since())
  }

  @Test fun aFailedStreamLetsOthersPlayAndTryAgainPausesThemAgain() {
    playing()
    assertTrue(fail())
    assertEquals(listOf("others play", "failed", "stop"), since())
    assertTrue(player.open("rtsp://camera", 1))
    prepare()
    assertEquals(listOf("stop", "playing", "start", "pause others"), since())
  }

  @Test fun leavingThePageLetsOthersPlayAndComingBackPausesThemAgain() {
    playing()
    foreground = false
    player.stop()
    assertEquals(listOf("stop", "others play"), since())
    prepare(); fail()
    assertTrue("nothing starts behind another page: $log", since().isEmpty())
    foreground = true
    player.resume(); prepare()
    assertEquals(listOf("connect", "playing", "start", "pause others"), since())
  }

  @Test fun closingTheViewerLetsOthersPlayOnce() {
    playing()
    val late = prepared!!
    player.stop(); player.release()
    assertEquals(listOf("stop", "others play", "stop"), since())
    late.onPrepared(Mockito.mock(MediaPlayer::class.java))
    assertTrue(since().isEmpty())
  }

  @Test fun closingWithoutAStopLetsOthersPlayToo() {
    playing()
    player.release()
    assertEquals(listOf("stop", "others play"), since())
  }

  /** Left to itself, it asks for the focus for good, and lets Android turn down a ringing alarm with it. */
  @Test fun noVideoViewAsksForTheFocusItself() {
    val videos = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
        .associate { it.name to it.readText() }.filterValues { "android.widget.VideoView" in it && " VideoView(" in it || "view: VideoView" in it }
    assertEquals(setOf("CameraViewerActivity.kt", "CameraStreamPlayer.kt"), videos.keys)
    assertTrue("setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)" in videos.getValue("CameraStreamPlayer.kt"))
    assertTrue("CameraStreamPlayer(this" in videos.getValue("CameraViewerActivity.kt"))
  }
}
