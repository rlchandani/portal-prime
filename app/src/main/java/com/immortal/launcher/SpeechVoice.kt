/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Whether this Portal can speak: Meta Portals ship without a text-to-speech engine. */
internal data class SpeechVoice(
    val state: State,
    /** Package of the engine Android would use, when there is one. */
    val engine: String? = null,
    val offlineVoices: Int = 0,
    val language: String = "",
) {
  enum class State(val code: String) {
    READY("ready"),
    NO_ENGINE("no_engine"),
    NO_VOICE("no_voice"),
    /** An engine is installed but did not start in time. */
    NOT_ANSWERING("engine_not_answering"),
    /** It took announcements but never finished them ([EngineTrust]). */
    PAUSED("engine_paused"),
  }

  val refusal: SpeakResult? get() = when (state) {
    State.READY -> null
    State.NO_VOICE -> SpeakResult.NO_VOICE
    State.NO_ENGINE -> SpeakResult.NO_ENGINE
    State.NOT_ANSWERING -> SpeakResult.ENGINE_STUCK
    State.PAUSED -> SpeakResult.ENGINE_PAUSED
  }

  /** The line under the Settings switch. */
  val summary: String get() = when (state) {
    State.READY -> if (offlineVoices > 0) "Voice ready. $offlineVoices offline ${if (offlineVoices == 1) "voice" else "voices"} on this Portal."
        else "Voice ready."
    State.NO_ENGINE -> "This Portal can't speak yet: it has no text-to-speech engine. Install one, such as Portal TTS from Apps."
    State.NO_VOICE -> "The text-to-speech engine has no voice for this Portal's language. Add one in the engine's own app."
    State.NOT_ANSWERING -> "The text-to-speech engine on this Portal isn't answering."
    State.PAUSED -> "The text-to-speech engine stopped answering twice in a row, so speech is paused for 10 minutes."
  }

  companion object {
    private const val START_TIMEOUT_MS = 4_000L

    /** Pure: [languageResult] is what `isLanguageAvailable` or `setLanguage` answered. */
    fun judge(engine: String?, languageResult: Int, chosenVoiceInstalled: Boolean, offlineVoices: Int, language: String) =
        SpeechVoice(if (languageResult >= TextToSpeech.LANG_AVAILABLE || chosenVoiceInstalled) State.READY else State.NO_VOICE,
            engine, offlineVoices, language)

    private const val PROBE_TIMEOUT_MS = 6_000L
    private var probing: Thread? = null

    /**
     * Starts the engine, asks, and shuts it down again. Makes no sound. Blocks for a few seconds at
     * most, never on the main thread: the engine is asked on a thread of its own, which is given up on
     * if it hangs. While that thread is still stuck no other is started.
     */
    fun probe(context: Context): SpeechVoice {
      check(Looper.myLooper() != Looper.getMainLooper()) { "the speech probe blocks" }
      return bounded(PROBE_TIMEOUT_MS) { ask(context) }
    }

    /** Runs [ask] for at most [timeoutMs]; pure apart from its thread. */
    @Synchronized
    internal fun bounded(timeoutMs: Long, ask: () -> SpeechVoice): SpeechVoice {
      if (probing?.isAlive == true) return SpeechVoice(State.NOT_ANSWERING)
      val answer = AtomicReference<SpeechVoice>()
      probing = Thread({ answer.set(runCatching(ask).getOrNull()) }, "announce-probe").apply { isDaemon = true; start(); join(timeoutMs) }
      return answer.get() ?: SpeechVoice(State.NOT_ANSWERING)
    }

    private fun ask(context: Context): SpeechVoice {
      val app = context.applicationContext
      val installed = runCatching {
        app.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
      }.getOrNull().orEmpty()
      if (installed.isEmpty()) return SpeechVoice(State.NO_ENGINE)
      val started = CountDownLatch(1)
      var ok = false
      var engine: TextToSpeech? = null
      return try {
        engine = TextToSpeech(app) { status -> ok = status == TextToSpeech.SUCCESS; started.countDown() }
        if (!started.await(START_TIMEOUT_MS, TimeUnit.MILLISECONDS) || !ok) return SpeechVoice(State.NOT_ANSWERING, engine.defaultEngine)
        val locale = Locale.getDefault()
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        val chosen = ChimeConfig.load(app).spokenVoice
        judge(engine.defaultEngine, engine.isLanguageAvailable(locale), voices.any { it.name == chosen },
            voices.count { !it.isNetworkConnectionRequired }, locale.toLanguageTag())
      } catch (_: Exception) {
        SpeechVoice(State.NOT_ANSWERING)
      } finally {
        runCatching { engine?.shutdown() }
      }
    }
  }
}
