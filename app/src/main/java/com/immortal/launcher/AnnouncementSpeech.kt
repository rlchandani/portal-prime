/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The calls an announcement makes into a text-to-speech engine. Any of them may never return. */
internal interface SpeechEngine {
  fun chooseVoice()
  fun useAttributes()
  /** [ended] on any thread: true when everything was said. False when the engine refuses a listener. */
  fun listen(ended: (Boolean) -> Unit): Boolean
  fun speak(text: String, volume: Float): Boolean
  fun shutdown()
}

/**
 * One announcement on one engine. Every engine call, starting it included, runs on this object's own
 * thread, so an engine that hangs strands only that thread: never the queue, the main thread or the
 * next announcement, which gets a new engine. [OneShotSpeechOwner] keeps start, speech and shutdown in
 * order.
 */
internal class AnnouncementSpeech(
    /** Starts an engine; the callback says whether it came up, on any thread. */
    private val create: (ready: (Boolean) -> Unit) -> SpeechEngine,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private val calls = ThreadPoolExecutor(1, 1, IDLE_MS, TimeUnit.MILLISECONDS, LinkedBlockingQueue(),
      { r -> Thread(r, "announce-engine").apply { isDaemon = true } }).apply { allowCoreThreadTimeOut(true) }
  @Volatile private var callSince: Long? = null
  @Volatile private var engine: SpeechEngine? = null

  /** An engine call has been going on for longer than any healthy one. */
  val stuck: Boolean get() = callSince?.let { now() - it >= STUCK_MS } == true

  /** [onEnd] is called at most once, on any thread. Returns at once with a stop that also never blocks. */
  fun say(text: String, volume: Float, onEnd: (Boolean) -> Unit): () -> Unit {
    val over = AtomicBoolean()
    val completed = AtomicBoolean()
    fun end() { if (over.compareAndSet(false, true)) onEnd(completed.get()) }
    lateinit var owner: OneShotSpeechOwner<SpeechEngine>
    owner = OneShotSpeechOwner(
        ready = { e ->
          e.chooseVoice()
          e.useAttributes()
          val listening = e.listen { said -> if (said) completed.set(true); call { owner.finish() } }
          owner.submitted(listening && e.speak(text, volume))
        },
        release = { e ->
          end()
          call { e.shutdown() }
        })
    call {
      runCatching { create { ok -> call { owner.initialized(ok) } } }
          .onSuccess { engine = it; owner.created(it) }
          .onFailure { end() }
    }
    return {
      call { owner.finish() }
      // The engine's own thread is stranded in a call: try to silence it from outside, once.
      if (callSince != null) Thread({ runCatching { engine?.shutdown() } }, "announce-silence").apply { isDaemon = true }.start()
      end()
    }
  }

  private fun call(block: () -> Unit) = calls.execute {
    callSince = now()
    try {
      runCatching(block)
    } finally {
      callSince = null
    }
  }

  companion object {
    const val STUCK_MS = 8_000L
    private const val IDLE_MS = 2_000L
  }
}

/**
 * The last resort behind [AnnouncementQueue]'s own time limit: closes what an announcement holds (the
 * "Hey Jarvis" pause and the music's ducking) from a timer of its own, whatever every other thread is
 * doing. [renew] at the start of each announcement.
 */
internal class HoldGuard(private val capMs: Long, private val onExpired: () -> Unit, private val hold: Closeable) : Closeable {
  private val open = AtomicBoolean(true)
  private var expiry: ScheduledFuture<*>? = null

  val active: Boolean get() = open.get()

  init { renew() }

  @Synchronized
  fun renew() {
    expiry?.cancel(false)
    if (open.get()) expiry = timer.schedule({ if (release()) onExpired() }, capMs, TimeUnit.MILLISECONDS)
  }

  override fun close() {
    synchronized(this) { expiry?.cancel(false) }
    release()
  }

  private fun release(): Boolean = open.compareAndSet(true, false).also { if (it) runCatching { hold.close() } }

  private companion object {
    val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "announce-guard").apply { isDaemon = true } }
  }
}

/** [SpeechEngine] over Android's, with the voice chosen in Settings › Sounds. */
internal class AndroidSpeechEngine(context: Context, private val attributes: AudioAttributes, ready: (Boolean) -> Unit) : SpeechEngine {
  private val voiceName = ChimeConfig.load(context).spokenVoice
  private val tts = TextToSpeech(context.applicationContext) { status -> ready(status == TextToSpeech.SUCCESS) }

  override fun chooseVoice() = ChimePlayer.applyVoice(tts, voiceName)

  override fun useAttributes() { tts.setAudioAttributes(attributes) }

  override fun listen(ended: (Boolean) -> Unit): Boolean =
      tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
        override fun onStart(id: String?) = Unit
        override fun onDone(id: String?) = ended(true)
        @Deprecated("Android compatibility callback")
        override fun onError(id: String?) = ended(false)
        override fun onError(id: String?, errorCode: Int) = ended(false)
        override fun onStop(id: String?, interrupted: Boolean) = ended(false)
      }) != TextToSpeech.ERROR

  override fun speak(text: String, volume: Float): Boolean =
      tts.speak(text, TextToSpeech.QUEUE_FLUSH, ChimePlayer.speechParams(volume, voiceName), "announcement") == TextToSpeech.SUCCESS

  override fun shutdown() {
    runCatching { tts.shutdown() }.onFailure { Log.w("HearthpaneAnnounce", "engine shutdown: ${it.javaClass.simpleName}") }
  }
}
