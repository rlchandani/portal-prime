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
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * One-shot `MediaPlayer` wrapper for MQTT-notify chimes (see `MqttPublisher.handleNotify`).
 *
 * Routes to the alarm stream — `USAGE_ALARM` + `CONTENT_TYPE_SONIFICATION` via
 * [AudioAttributes], **not** `STREAM_MUSIC` or `STREAM_NOTIFICATION` — so a doorbell isn't
 * capped by Spotify's current volume (on Portal, notification and music share one slider;
 * only alarm is independent — see [startInternal]). Requests transient-may-duck focus so any
 * `STREAM_MUSIC` playback (Snapcast, cast, Spotify) ducks for the chime's duration and
 * restores after.
 *
 * Stops by itself after [PlaybackLimit.MAX_MS]. Single in-flight player; a new [play] releases the previous one. [release] is idempotent.
 * Failures (bad URL, codec mismatch, network) surface as a single `Log.w` and never throw —
 * the visual toast still renders. See `docs/design/mqtt-notifications.md` § *Sound*.
 */
object SoundPlayer {
  private const val TAG = "ImmortalSoundPlayer"
  private val main = Handler(Looper.getMainLooper())

  private const val SOUND_MAX_BYTES = 10 * 1024 * 1024
  private const val SOUND_BUDGET_MS = 10_000L
  private val requests = AtomicInteger()
  private val limit = PlaybackLimit { ms, stop -> main.postDelayed({ stop() }, ms) }

  @Volatile private var current: MediaPlayer? = null
  @Volatile private var focusRequest: AudioFocusRequest? = null
  @Volatile private var stashedContext: Context? = null

  /**
   * Play [source] (http(s) URL or local URI) at [volume] (0.0–1.0 of the alarm-stream
   * max, bounded by the user's system slider). Releases any in-flight player first. Returns at
   * once: false when [NotifySources] refuses [source], true when it will be tried. Fetching runs on
   * a worker, preparation and playback on `MediaPlayer`'s own thread.
   */
  fun play(context: Context, source: String, volume: Float): Boolean {
    val sound = NotifySources.sound(source) ?: run {
      Log.w(TAG, "sound refused: not a household address or an allowed file")
      return false
    }
    val app = context.applicationContext
    val request = requests.incrementAndGet()
    fun start(done: () -> Unit = {}, open: (MediaPlayer) -> Unit) = main.post {
      CriticalPing.household.after({ ms, block -> main.postDelayed({ block() }, ms) }) {
        // A newer sound or a release while this one was still being fetched, or held, wins.
        try {
          if (requests.get() == request) startInternal(app, volume.coerceIn(0f, 1f), open)
        } finally {
          done()
        }
      }
    }
    when (sound) {
      is NotifySources.Source.LocalFile -> start { player -> openFile(player, sound.file) }
      is NotifySources.Source.Content -> start { player -> player.setDataSource(app, Uri.parse(sound.uri)) }
      is NotifySources.Source.Remote -> HouseholdFetch.execute {
        // Fetched here rather than by MediaPlayer, which would look the host up again itself, follow
        // redirects anywhere and read without a limit.
        runCatching {
              val bytes = HouseholdFetch.bytes(sound.url, SOUND_MAX_BYTES, SOUND_BUDGET_MS)
              val file = File.createTempFile("notify", ".snd", app.cacheDir)
              runCatching { file.writeBytes(bytes) }.onFailure { file.delete(); throw it }
              // The open file stays readable to the player after its name is gone.
              start(done = { file.delete() }) { player -> openFile(player, file) }
            }
            .onFailure { Log.w(TAG, "sound fetch failed: ${Http.logSafeUrl(sound.url)} (${it.javaClass.simpleName})") }
      }
      is NotifySources.Source.Inline -> return false
    }
    return true
  }

  private fun openFile(player: MediaPlayer, file: File) =
      FileInputStream(file).use { player.setDataSource(it.fd) }

  /** Stop and free any active player. Safe to call from any thread; safe to call repeatedly. */
  fun release() {
    requests.incrementAndGet()
    main.post { releaseInternal() }
  }

  private fun startInternal(appContext: Context, volume: Float, open: (MediaPlayer) -> Unit) {
    stashedContext = appContext
    // Release a previous player, but on a worker so a slow `stop()` doesn't ANR if we're
    // already on the main thread. The new player gets installed immediately below.
    val previous = current
    current = null
    limit.end()
    if (previous != null) {
      Thread { runCatching { previous.release() } }.apply { isDaemon = true }.start()
    }

    val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    // STREAM_ALARM, not STREAM_NOTIFICATION: on Portal, the "media volume" slider drives a
    // single linked group (SYSTEM/RING/MUSIC/NOTIFICATION/SYSTEM_ENFORCED/DTMF/TTS), so
    // STREAM_NOTIFICATION isn't actually separable from music volume on this hardware. Only
    // STREAM_ALARM and STREAM_VOICE_CALL are independent. Alarm is loud-by-default and the
    // semantic match for "audible alert that needs attention." DND suppression is still
    // enforced upstream in MqttPublisher.handleNotify (we gate the call to play() on the
    // interruption filter), so this routing change doesn't break the polite-in-DND rule.
    val attrs =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    // Abandon any focus held by a just-replaced chime before requesting again. Without this,
    // a second notify overwrites `focusRequest` with the new request and leaks the old one —
    // it's never abandoned, so STREAM_MUSIC stays ducked after the chime ends.
    abandonFocus(am)

    // Transient-may-duck: STREAM_MUSIC ducks for our (alarm-stream) chime and resumes when we
    // abandon focus. If a call holds STREAM_VOICE_CALL focus, this request is denied — we
    // silently don't play, which is the documented in-call behavior.
    val granted = requestFocus(am, attrs)
    if (!granted) {
      // Common when a Messenger/WhatsApp call is active; documented behavior.
      Log.i(TAG, "audio focus denied; skipping chime")
      return
    }

    val created = MediaPlayer()
    val player =
        runCatching {
              created.apply {
                setAudioAttributes(attrs)
                setVolume(volume, volume)
                open(this)
                setOnPreparedListener { it.start() }
                setOnCompletionListener { mp ->
                  if (current === mp) { current = null; limit.end() }
                  runCatching { mp.release() }
                  abandonFocus(am)
                }
                setOnErrorListener { mp, what, extra ->
                  Log.w(TAG, "playback error what=$what extra=$extra")
                  if (current === mp) { current = null; limit.end() }
                  runCatching { mp.release() }
                  abandonFocus(am)
                  true // we've handled it
                }
                prepareAsync()
              }
            }
            .onFailure {
              Log.w(TAG, "sound could not be opened: ${it.javaClass.simpleName}")
              runCatching { created.release() }
              abandonFocus(am)
            }
            .getOrNull()

    current = player
    if (player != null) limit.start { if (current === player) releaseInternal() }
  }

  private fun releaseInternal() {
    val mp = current
    current = null
    limit.end()
    if (mp != null) runCatching { mp.release() }
    val am = stashedContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    abandonFocus(am)
  }

  private fun requestFocus(am: AudioManager?, attrs: AudioAttributes): Boolean {
    if (am == null) return false
    return if (Build.VERSION.SDK_INT >= 26) {
      val req =
          AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
              .setAudioAttributes(attrs)
              // Else another app's duck would turn down all our sounds, an alarm too ([LowerOthers]). Needs a listener.
              .setOnAudioFocusChangeListener { }
              .setWillPauseWhenDucked(true)
              .build()
      focusRequest = req
      am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    } else {
      @Suppress("DEPRECATION")
      am.requestAudioFocus(
          null,
          AudioManager.STREAM_ALARM,
          AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
      ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }
  }

  private fun abandonFocus(am: AudioManager?) {
    am ?: return
    if (Build.VERSION.SDK_INT >= 26) {
      focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
    } else {
      @Suppress("DEPRECATION") runCatching { am.abandonAudioFocus(null) }
    }
    focusRequest = null
  }
}
