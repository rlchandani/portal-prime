/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.media.AudioManager
import android.os.Build
import android.widget.VideoView

/**
 * One saved camera's stream in a [VideoView]: opening, stopping, coming back, and other apps' music while it plays.
 *
 * On Android 10 a VideoView asks for the audio focus itself, for good (music never came back) and without the flag that
 * keeps another app's notification from turning down every sound of this app, a ringing alarm included ([LowerOthers]).
 * So it is told not to, and [pauseOthers] holds others from the first frame until the stream fails, stops or is released.
 * Playing never waits for that answer. Main thread only.
 */
internal class CameraStreamPlayer(
    private val view: VideoView,
    private val pauseOthers: () -> LowerOthers.Hold,
    private val canPlay: () -> Boolean,
    private val onPlaying: () -> Unit,
    private val onFailed: () -> Unit,
) {
  private var opened: Int? = null
  private var released = false
  private var others: LowerOthers.Hold? = null

  init {
    // Kept by the view for every later open: this one, "Try again" and the return to the page.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) view.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
    view.setOnPreparedListener { player ->
      if (!released && canPlay()) {
        onPlaying()
        player.isLooping = true
        view.start()
        if (others == null) others = pauseOthers()
      }
    }
    view.setOnErrorListener { _, _, _ ->
      letOthersPlay()
      if (!released && canPlay()) {
        onFailed()
        view.stopPlayback()
      }
      true
    }
  }

  /** Opens [url] once per [attempt]; true when this call did. */
  fun open(url: String, attempt: Int): Boolean {
    if (opened == attempt) return false
    stop()
    opened = attempt
    view.setVideoPath(url)
    return true
  }

  /** The page left the screen; the view stays, and [resume] connects again. */
  fun stop() {
    view.stopPlayback()
    letOthersPlay()
  }

  fun resume() = view.resume()

  fun release() {
    released = true
    view.setOnPreparedListener(null)
    view.setOnErrorListener(null)
    stop()
    view.setMediaController(null)
  }

  private fun letOthersPlay() {
    others?.release()
    others = null
  }
}
