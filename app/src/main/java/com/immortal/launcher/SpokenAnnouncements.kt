/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import com.immortal.launcher.jarvis.wake.MicClaims
import com.immortal.launcher.jarvis.wake.WakeAudioFacts
import java.io.Closeable
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Speaks the `speak` line of a notification ([NotifyDelivery]) when "Spoken announcements" is on.
 * [AnnouncementQueue] holds the rules; this is the Android side, on one worker thread.
 *
 * It speaks on the media stream at the level the room has set and never raises it, so
 * [MusicNightGuard]'s cap holds; and it is silent through quiet hours anyway. While it speaks it holds
 * a [MicClaims] claim, which pauses "Hey Jarvis" the same way the intercom does: wake listening has no
 * echo cancelling for our own voice. [HoldGuard] ends that claim and the ducking on time whatever
 * happens. Each announcement gets its own engine, on its own thread ([AnnouncementSpeech]).
 */
internal class SpokenAnnouncements private constructor(private val app: Context) : AnnouncementQueue.Port {
  private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "announce").apply { isDaemon = true } }
  private val main = Handler(Looper.getMainLooper())
  private val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
  private val queue = AnnouncementQueue(this, trust = trust)
  private var voice: SpeechVoice? = null
  private var voiceAt = 0L
  /** The latest engine; kept only to know whether it is still hanging. */
  private var speech: AnnouncementSpeech? = null
  @Volatile private var guard: HoldGuard? = null

  /** Ask to speak and learn what became of it. Blocks for a few seconds at most; not on the main thread. */
  fun ask(text: String, volume: Float, delayMs: Long): SpeakResult =
      runCatching { worker.submit<SpeakResult> { offer(text, volume, delayMs) }.get(ANSWER_MS, TimeUnit.MILLISECONDS) }
          .getOrDefault(SpeakResult.UNCONFIRMED)

  /** Ask to speak from any thread, without an answer. */
  fun post(text: String, volume: Float, delayMs: Long) = worker.execute { offer(text, volume, delayMs) }

  fun stop() = worker.execute { if (queue.stop()) Log.i(TAG, "stopped") }

  data class Status(val enabled: Boolean, val voice: SpeechVoice, val speaking: Boolean, val waiting: Int, val lastEnd: String?)

  /** Null when the Portal is too busy to say. Silent. */
  fun status(): Status? = runCatching {
    worker.submit<Status> {
      val known = when {
        trust.paused(now()) -> SpeechVoice(SpeechVoice.State.PAUSED)
        speech?.stuck == true -> SpeechVoice(SpeechVoice.State.NOT_ANSWERING)
        else -> voice()
      }
      Status(AnnounceConfig.load(app).spoken, known, queue.speaking, queue.waitingCount, queue.lastEnd ?: lastFailure)
    }.get(ANSWER_MS, TimeUnit.MILLISECONDS)
  }.getOrNull()

  private fun offer(text: String, volume: Float, delayMs: Long): SpeakResult {
    val result = if (!AnnounceConfig.load(app).spoken) SpeakResult.OFF else queue.offer(text, volume, delayMs)
    Log.i(TAG, "announcement: ${result.code}") // never the text
    return result
  }

  // --- AnnouncementQueue.Port, on the worker ---------------------------------

  override fun now(): Long = System.nanoTime() / 1_000_000

  override fun later(delayMs: Long, block: () -> Unit) {
    worker.schedule({ runCatching(block) }, delayMs, TimeUnit.MILLISECONDS)
  }

  override fun pingLeftMs(): Long = CriticalPing.household.leftMs()

  override fun refusal(): SpeakResult? = facts(askJarvis = false).refusal()
      ?: SpeakResult.ENGINE_STUCK.takeIf { speech?.stuck == true }
      ?: voice().refusal
      ?: facts(askJarvis = true).refusal()

  private fun voice(): SpeechVoice {
    val age = now() - voiceAt
    voice?.takeIf { it.state == SpeechVoice.State.READY && age < VOICE_GOOD_MS || age < VOICE_BAD_MS }?.let { return it }
    return SpeechVoice.probe(app).also { voice = it; voiceAt = now() }
  }

  /** [askJarvis] costs a call into Jarvis, so it is made last. Anything unreadable forbids speaking. */
  private fun facts(askJarvis: Boolean): SpeechFacts {
    val quiet = runCatching { DinnerQuiet.isQuiet(ChimeConfig.load(app), System.currentTimeMillis(), TimeZone.getDefault()) }
    val filter = (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.currentInterruptionFilter
    return SpeechFacts(
        quietHours = quiet.getOrDefault(true),
        doNotDisturb = filter != null && filter != NotificationManager.INTERRUPTION_FILTER_ALL,
        callActive = inCall(),
        // Our own claim, while the next in line is asked for, is not someone else's.
        micClaimed = MicClaims.active && !holding,
        jarvisBusy = HearthpaneWake.engaged.value || othersRecording() || askJarvis && jarvisInFront(),
        streamVolume = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0)
  }

  private fun inCall(): Boolean =
      runCatching { Calling.state.value.busy }.getOrDefault(true) || DreamPolicy.inStockHandoff ||
          WakeAudioFacts.read(audio).systemCall

  /** Any recording beyond the wake detector's own: Jarvis listening, or another app. */
  private fun othersRecording(): Boolean {
    val count = runCatching { audio?.activeRecordingConfigurations?.size }.getOrNull() ?: 0
    return count > if (HearthpaneWake.listening.value) 1 else 0
  }

  private fun jarvisInFront(): Boolean =
      runCatching { RemoteCompanionJarvis.status(app).optBoolean("foreground") }.getOrDefault(false)

  @Volatile private var holding = false

  override fun hold(): Closeable? {
    val am = audio ?: return null
    val request = if (Build.VERSION.SDK_INT >= 26) AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(SPEECH)
        // A call, an alarm or Jarvis wants the room: they win, at once. A short duck is our own chime.
        .setOnAudioFocusChangeListener({ change ->
          if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop()
        }, main)
        .setWillPauseWhenDucked(true) // else another app's duck turns down an alarm of ours too ([LowerOthers])
        .build() else null
    // Give our own wake recording a moment to end before counting who else records.
    val recording = object : AudioManager.AudioRecordingCallback() {
      override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) =
          later(RECORDING_SETTLE_MS) { if (holding && othersRecording()) queue.stop() }
    }
    val claim = MicClaims.claim()
    holding = true
    val calls = CoroutineScope(Dispatchers.Default).launch { Calling.state.collect { if (it.busy) stop() } }
    // Armed before the audio system is asked for anything: those calls can hang too.
    val held = HoldGuard(HARD_CAP_MS, onExpired = ::abandon) {
      holding = false
      claim.close() // first: the one thing that must not depend on the audio system answering
      calls.cancel()
      if (request != null) runCatching { am.abandonAudioFocusRequest(request) }
      runCatching { am.unregisterAudioRecordingCallback(recording) }
    }
    guard = held
    val granted = request == null || am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    runCatching { am.registerAudioRecordingCallback(recording, main) }
    if (granted && held.active) return held
    held.close()
    // The guard may have run before the late answer above: give back whatever that answer brought.
    if (request != null) runCatching { am.abandonAudioFocusRequest(request) }
    runCatching { am.unregisterAudioRecordingCallback(recording) }
    return null
  }

  /** Our own time limit did not run, so this worker is stuck: leave it behind and start afresh next time. */
  private fun abandon() {
    Log.w(TAG, "announcement held the sound too long; released")
    lastFailure = "timed_out"
    trust.timedOut(now())
    synchronized(Companion) { if (instance === this) instance = null }
    stop()
  }

  override fun speak(text: String, volume: Float, done: (Boolean) -> Unit): () -> Unit {
    guard?.renew()
    val next = AnnouncementSpeech(create = { ready -> AndroidSpeechEngine(app, SPEECH, ready) }).also { speech = it }
    return next.say(text, volume) { ok -> worker.execute { done(ok) } }
  }

  companion object {
    private const val TAG = "HearthpaneAnnounce"
    private const val ANSWER_MS = 9_000L
    private const val VOICE_GOOD_MS = 10 * 60_000L
    private const val VOICE_BAD_MS = 15_000L
    private const val RECORDING_SETTLE_MS = 400L
    /** Beyond [AnnouncementQueue.MAX_SPEECH_MS], which normally ends things first. */
    private const val HARD_CAP_MS = 55_000L
    @Volatile private var lastFailure: String? = null
    private val trust = EngineTrust()

    /** The media stream, as speech: music apps duck for it and the room's own volume applies. */
    private val SPEECH: AudioAttributes by lazy {
      AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }

    @Volatile private var instance: SpokenAnnouncements? = null

    fun of(context: Context): SpokenAnnouncements =
        instance ?: synchronized(this) { instance ?: SpokenAnnouncements(context.applicationContext).also { instance = it } }

    /** Stop without creating anything when nothing ever spoke. */
    fun stopIfAny() { instance?.stop() }
  }
}
