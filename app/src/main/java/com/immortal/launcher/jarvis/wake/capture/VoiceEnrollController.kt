/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import com.immortal.launcher.jarvis.wake.LiveKitScorer
import com.immortal.launcher.jarvis.wake.MicClaims
import com.immortal.launcher.jarvis.wake.SpeakerAssets
import com.immortal.launcher.jarvis.wake.SpeakerEnroll
import com.immortal.launcher.jarvis.wake.SpeakerModel
import com.immortal.launcher.jarvis.wake.SpeakerProfile
import com.immortal.launcher.jarvis.wake.SpeakerProfileStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/** What the voice screen renders: the enrollment [state] plus who is already enrolled ([people], id to name). */
internal data class VoiceEnrollUi(val state: VoiceEnrollState, val people: List<Pair<String, String>>)

/**
 * Drives Siri-style on-device enrollment ([SpeakerEnroll]): five "Hey Jarvis" takes through [WakeCaptureSession]
 * (raw `VOICE_RECOGNITION` 16 kHz mono — the wake engine's own source), each judged by the bundled livekit stage 1 and
 * trimmed to the 1.5 s ending at its peak; then the padded profile is embedded, saved ([SpeakerProfileStore]) and the
 * wake engine rebuilt with it. The mic is claimed for the whole flow so "Hey Jarvis" between takes never opens Jarvis.
 * Models load on a worker thread on first use and are freed by [dispose]. Main thread API; nothing is uploaded, and only
 * counts are logged.
 */
internal class VoiceEnrollController(private val context: Context) {
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor { Thread(it, "voice-enroll").apply { isDaemon = true } }
  private val session = WakeCaptureSession(SessionEvents())
  private var state = VoiceEnrollState()
  private var claim: MicClaims.Claim? = null
  /** Worker thread only. */
  private var stage1: LiveKitScorer? = null
  private var model: SpeakerModel? = null

  private val _ui = MutableStateFlow(VoiceEnrollUi(state, emptyList()))
  val ui: StateFlow<VoiceEnrollUi> = _ui.asStateFlow()

  init {
    refreshPeople()
  }

  /** Start teaching [who]'s voice from take 1 (re-teaching replaces their profile once all five are in). */
  fun start(who: VoiceSpeaker) {
    if (state.phase != EnrollPhase.HOME && state.phase != EnrollPhase.DONE && state.phase != EnrollPhase.FAILED) return
    if (claim == null) claim = MicClaims.claim()
    publish(state.start(who))
    listen()
  }

  /** Ask for the refused take again. */
  fun again() {
    publish(state.again())
    if (state.phase == EnrollPhase.LISTENING) listen()
  }

  /** Back to the voice list; anything recorded is discarded. */
  fun cancel() {
    main.removeCallbacks(listenNext)
    session.cancel()
    release()
    publish(state.cancel())
  }

  /** "Forget my voice": remove [id]'s profile and rebuild the wake engine without it. */
  fun forget(id: String) {
    worker.execute {
      SpeakerProfileStore.update(context) { cur -> cur?.without(id) }
      Log.i(TAG, "voice forgotten (${SpeakerProfileStore.people(context).size} left)")
      HearthpaneWake.refresh(context)
      main.post { refreshPeople() }
    }
  }

  /** Leaving the screen: stop everything and free the models. */
  fun dispose() {
    cancel()
    worker.execute { stage1?.close(); stage1 = null; model?.close(); model = null }
    worker.shutdown()
  }

  private val listenNext = Runnable { if (state.phase == EnrollPhase.LISTENING) session.start(SpeakerEnroll.TAKE_MS) }

  private fun listen() {
    main.removeCallbacks(listenNext)
    main.postDelayed(listenNext, LISTEN_DELAY_MS)
  }

  private fun judge(pcm: ByteArray) {
    publish(state.checking())
    worker.execute {
      val result = runCatching {
        val lk = stage1 ?: LiveKitScorer.create(context)?.also { stage1 = it } ?: error("stage 1 unavailable")
        lk.reset()
        SpeakerEnroll.judge(SpeakerEnroll.samples(pcm), lk::step)
      }.onFailure { Log.w(TAG, "voice take not judged: ${it.message}") }.getOrNull()
      main.post { onJudged(result) }
    }
  }

  private fun onJudged(result: SpeakerEnroll.Take?) {
    if (state.phase != EnrollPhase.CHECKING) return
    if (result == null) { publish(state.saved(false)); release(); return }
    Log.i(TAG, "voice take ${state.take}: ${result.javaClass.simpleName}")
    publish(state.judged(result))
    when (state.phase) {
      EnrollPhase.LISTENING -> listen()
      EnrollPhase.SAVING -> save()
      else -> Unit
    }
  }

  private fun save() {
    val who = state.speaker ?: return
    val windows = state.windows
    worker.execute {
      val ok = runCatching {
        val m = model ?: SpeakerModel.create(context)?.also { model = it } ?: error("speaker model unavailable")
        val rows = SpeakerEnroll.rows(windows, SpeakerAssets.noise(context), m::embed)
            .map { e -> DoubleArray(e.size) { e[it].toDouble() } }
        val saved = SpeakerProfileStore.update(context) { cur ->
          (cur ?: SpeakerProfileStore.empty(context)).with(SpeakerProfile(who.id, who.name, rows))
        }
        checkNotNull(saved) { "not saved" }
      }.onFailure { Log.w(TAG, "voice not saved: ${it.message}") }.isSuccess
      if (ok) HearthpaneWake.refresh(context) // rebuild the wake engine with the new profile
      main.post { release(); publish(state.saved(ok)); refreshPeople() }
    }
  }

  private fun release() {
    claim?.close()
    claim = null
  }

  private fun refreshPeople() {
    worker.execute {
      val people = SpeakerProfileStore.people(context)
      main.post { _ui.value = VoiceEnrollUi(state, people) }
    }
  }

  private fun publish(next: VoiceEnrollState) {
    state = next
    _ui.value = _ui.value.copy(state = next)
  }

  private inner class SessionEvents : WakeCaptureSession.Events {
    override fun onCaptured(pcm: ByteArray) {
      if (state.phase == EnrollPhase.LISTENING) judge(pcm)
    }

    override fun onFailed(reason: String) {
      Log.w(TAG, "voice take not recorded: $reason")
      if (state.phase == EnrollPhase.LISTENING) publish(state.micFailed())
    }
  }

  private companion object {
    const val TAG = "VoiceEnroll"
    /** A beat between takes so each prompt is read before the mic opens. */
    const val LISTEN_DELAY_MS = 600L
  }
}
