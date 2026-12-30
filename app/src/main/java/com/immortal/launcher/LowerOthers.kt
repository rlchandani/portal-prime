/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.immortal.launcher.jarvis.wake.WakeAudioFacts
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Lowers other apps' music and video while an alarm, a timer or a critical ping sounds, and lets it come back. A camera
 * someone watches pauses it instead ([pausing]).
 *
 * Strictly a courtesy: the sound never waits for the answer, and a refusal or a later loss changes nothing about it.
 * During a call nothing is asked; a [during] hold asks once the call is over, if its sound still rings.
 * A [during] hold ends by itself after its limit, whatever happened to its owner; Android ends any hold if the process
 * dies. Each hold is its own entry in Android's focus stack, so with two sounds others stay low until both are over.
 */
internal object LowerOthers {
  fun interface Hold { fun release() }

  /** The audio system, as one hold sees it. Called from one worker thread only. */
  interface Audio {
    /** A call, or its ring, has the audio: other sound is its business, and it must not be disturbed. */
    fun inCall(): Boolean
    fun ask()
    fun giveBack()
  }

  private val NOTHING = Hold {}

  /** Calls into the audio system can hang, so never on the thread that rings. One thread keeps ask before give back. */
  private val worker by lazy {
    Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lower-others").apply { isDaemon = true } }
  }

  /** Replaced in tests. */
  @Volatile internal var ask: (Context, Long) -> Hold = { context, maxMs -> fromAndroid(context, maxMs, Wish.LOWER) }

  /** Replaced in tests. */
  @Volatile internal var askToPause: (Context) -> Hold = { context -> fromAndroid(context, null, Wish.PAUSE) }

  /** Lowers others until [Hold.release], [maxMs] at most. Returns at once, never throws. Any thread. */
  fun during(context: Context, maxMs: Long): Hold =
      runCatching { ask(context, maxMs) }.onFailure { Log.w(TAG, "others stay as they are", it) }.getOrDefault(NOTHING)

  /**
   * Pauses others until [Hold.release], for a video with sound that someone watches; they play on afterwards. There is no
   * limit, so whoever asks must release it wherever the video can end. Returns at once, never throws. Any thread.
   */
  fun pausing(context: Context): Hold =
      runCatching { askToPause(context) }.onFailure { Log.w(TAG, "others play on", it) }.getOrDefault(NOTHING)

  private fun fromAndroid(context: Context, maxMs: Long?, wish: Wish): Hold {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return NOTHING
    val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return NOTHING
    return hold(AndroidAudio(manager, wish), maxMs) { delayMs, block -> worker.schedule(block, delayMs, TimeUnit.MILLISECONDS) }
  }

  /** The rules, apart from Android. [later] runs blocks one at a time, in order of when they are due. */
  internal fun hold(audio: Audio, maxMs: Long?, later: (Long, () -> Unit) -> Unit): Hold {
    var asked = false
    var over = false
    fun end() {
      if (over) return
      over = true
      // Also after a refusal or a failed request: giving back what was never given is harmless, keeping it is not.
      if (asked) runCatching { audio.giveBack() }.onFailure { Log.w(TAG, "giving back failed", it) }
    }
    fun askOutsideACall() {
      if (over) return
      // A call that can't be ruled out counts as one.
      if (runCatching { audio.inCall() }.getOrDefault(true)) {
        // An alarm rings on when the call ends, and music plays on: a call of ours doesn't pause it.
        if (maxMs != null) later(CALL_CHECK_MS, ::askOutsideACall)
        return
      }
      asked = true
      runCatching { audio.ask() }.onFailure { Log.w(TAG, "asking failed", it) }
    }
    if (maxMs != null) later(maxMs, ::end)
    later(0L, ::askOutsideACall)
    return Hold { later(0L, ::end) }
  }

  /** What others are asked to do, and the kind of sound that asks. */
  internal enum class Wish(val gain: Int, val usage: Int, val content: Int) {
    LOWER(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, AudioAttributes.USAGE_ALARM,
        AudioAttributes.CONTENT_TYPE_SONIFICATION),
    PAUSE(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, AudioAttributes.USAGE_MEDIA, AudioAttributes.CONTENT_TYPE_MOVIE),
  }

  /**
   * Transient, may duck: Android 10 itself turns down the music of an app that holds focus and turns it up again
   * afterwards, and nobody is told to stop. A plain transient request ([Wish.PAUSE]) pauses it. The usage is the sound's own.
   *
   * The listener is this object, so that each hold is a separate client to Android (an empty lambda would be one shared
   * object), and it does nothing: losing the focus must not touch a ringing alarm, or stop a camera.
   */
  @RequiresApi(Build.VERSION_CODES.O)
  internal class AndroidAudio(private val manager: AudioManager, private val wish: Wish = Wish.LOWER) :
      Audio, AudioManager.OnAudioFocusChangeListener {
    private val request: AudioFocusRequest by lazy {
      AudioFocusRequest.Builder(wish.gain)
          .setAudioAttributes(AudioAttributes.Builder().setUsage(wish.usage)
              .setContentType(wish.content).build())
          .setOnAudioFocusChangeListener(this)
          // Without this, Android turns down every sound of this app, a ringing alarm too, whenever another app's
          // notification asks to duck, and can leave it down. With it we are only told, and do nothing.
          .setWillPauseWhenDucked(true)
          .build()
    }

    override fun inCall(): Boolean = WakeAudioFacts.read(manager).systemCall

    override fun ask() {
      val granted = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
      if (!granted) Log.i(TAG, "refused; the sound plays all the same")
    }

    override fun giveBack() { manager.abandonAudioFocusRequest(request) }

    override fun onAudioFocusChange(change: Int) = Unit
  }

  /** How soon after a call a sound that still rings lowers others. */
  private const val CALL_CHECK_MS = 1_000L
  private const val TAG = "ImmortalLowerOthers"
}
