/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.immortal.launcher.jarvis.wake.monitor.MonitorRing
import com.immortal.launcher.jarvis.wake.monitor.WakeMonitor
import com.immortal.launcher.jarvis.wake.monitor.WakeMonitorPlan

/**
 * Listening sessions on the microphone. Each [start] runs one capture thread that reads 30 ms of 16 kHz PCM at a
 * time, gains it adaptively ([WakeAgc]), runs it through a [MicroFrontend] and the [WakeWordModel], and forgets it. The mic is released the moment a
 * session ends: [stop] (main thread, never blocking it) unblocks the read. A wake ends detection at once and is reported; the recorder
 * then bridges (reads and discards) until Jarvis's own recording is live, so Jarvis starts on a warm input.
 *
 * Audio never leaves this class: nothing is kept past the frontend's 30 ms window, logged or stored.
 *
 * When a [monitor] is supplied the mic runs in dry-run measurement mode: detection is unchanged (same AGC, model and
 * scoring), but a wake NEVER hands off — it is logged and suppressed — and the detector logs the full score envelope
 * once a second and saves short raw pre-AGC snippets around each low-probe crossing (see [WakeMonitorPlan]). With no
 * monitor the behaviour is exactly today's.
 */
internal class WakeMic(
    private val model: WakeWordModel,
    private val events: Events,
    private val monitor: WakeMonitor? = null,
    private val wakeWordLabel: String = "",
    private val nogap: Nogap? = null,
    private val verifier: WakeVerifier? = null,
) {
  /**
   * The zero-gap handoff sink (null off, or in monitor mode which suppresses handoffs). When present, the capture
   * loop keeps a [NogapBuffer] of the pre-roll and the warm-mic bridge audio it would otherwise discard, and hands
   * the whole buffer to [write] at the end of the bridge so Jarvis can play it into Gemini ahead of its live mic.
   */
  fun interface Nogap {
    fun write(pcm: ByteArray)
  }

  interface Events {
    /**
     * Capture thread: "Hey Jarvis" was heard at [uptimeMs] with smoothed [score]. Detection has ended; the recorder
     * stays open, discarding everything, until [stop] (Jarvis is recording) or at most 1.5 s (the warm-mic bridge).
     */
    fun onWake(uptimeMs: Long, score: Float)

    /** Capture thread: a session ended without a wake ([reason] is for the log). */
    fun onEnded(reason: String)
  }

  /**
   * One capture: its own flag, so a quick stop→start can never revive the previous thread. It waits for the
   * [previous] capture thread to finish first: the model and the mic belong to one session at a time.
   */
  private inner class Session(private val previous: Thread?) : Runnable {
    @Volatile var live = true
    @Volatile var record: AudioRecord? = null

    override fun run() {
      Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
      previous?.join(JOIN_MS)
      if (previous?.isAlive == true) return report(Outcome.Ended("previous capture still closing"))
      val rec = open() ?: return report(Outcome.Ended("mic unavailable"))
      record = rec
      // Best-effort: also switch OFF any platform (hardware) AGC effect on this session, so the board isn't quietly
      // compressing quiet ambient up before our own [WakeAgc] and [WakeFireGate] ever see it. May be a no-op on this
      // board (logged); the gate never depends on it — the gain cap + energy floor are the real levers (see class doc).
      val hardwareAgc = disableHardwareAgc(rec.audioSessionId)
      val outcome = try {
        if (live) listen(rec) else Outcome.Ended("stopped")
      } catch (e: RuntimeException) {
        Log.w(TAG, "wake capture failed: ${e.javaClass.simpleName}")
        Outcome.Ended("capture error")
      } finally {
        record = null
        runCatching { hardwareAgc?.release() }
        runCatching { rec.stop() }
        rec.release()
      }
      report(outcome)
    }

    private fun listen(rec: AudioRecord): Outcome {
      model.reset()
      val frontend = MicroFrontend()
      val pcm = ByteArray(READ_BYTES)
      val features = IntArray(MicroFilterbank.CHANNELS)
      var score = model.scoreTemplate
      var agc = WakeAgc()
      // Pre-AGC input energy over the detection window, for the orthogonal false-fire gate ([WakeFireGate]). Sized to
      // the model's score window and fed the raw read below, before the in-place gain.
      var preAgcWindow = WakeWindowLevel(maxFrames = score.window)
      // Rising-edge latch so the gate decides (and logs) once per trigger burst, not every 30 ms it stays triggered.
      var gatePrevTriggered = false
      // Zero-gap handoff: buffer the pre-roll and the bridge audio (null off / in monitor mode). Fed raw pre-AGC.
      val nogapBuffer = if (nogap != null) NogapBuffer() else null
      // Stage-2 verifier window: the most recent ~1.5 s of raw pre-AGC PCM, snapshot at a fire to confirm the owner
      // said the wake word (null when no personal verifier is staged — then the detector is stage-1 only). Runs in
      // monitor mode too (pass/fail logged, never fired) so the owner can measure it.
      val verifierRing = if (verifier != null) MonitorRing(VerifierFeatures.WIN * BYTES_PER_SAMPLE) else null
      var level: WakeLevel? = WakeLevel()
      var maxQ8 = 0
      var bestScore = 0f
      var tracedAt = SystemClock.uptimeMillis()
      // Monitor mode only: the full-envelope tick level (reset each second) and the rising-edge state so a snippet and
      // a "would-fire"/"suppressed" line are each logged once per crossing, not every 30 ms while the score lingers.
      var tickLevel = WakeLevel()
      var prevMean = 0f
      var wasTriggered = false
      monitor?.onSessionStart(System.currentTimeMillis())
      rec.startRecording()
      if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) return Outcome.Ended("mic busy")
      try {
        while (live) {
          val now = SystemClock.uptimeMillis()
          if (now - tracedAt >= TRACE_MS) {
            if (monitor != null) {
              // Every second, even when low, so the trial captures the whole score envelope. Numbers only.
              Log.i(TAG, "WAKE MONITOR tick: maxScore=${"%.2f".format(bestScore)} gain=${"%.1f".format(agc.gain)} " +
                  "rms=${tickLevel.dbfs?.let { "%.1f".format(it) } ?: "silent"} dBFS")
              tickLevel = WakeLevel()
            } else if (maxQ8 > TRACE_MIN_Q8) {
              // Numbers only, about once a second and only when the model stirred: lets a log show near misses.
              Log.i(TAG, "near wake: max q8 $maxQ8, best score ${"%.2f".format(bestScore)}, " +
                  "gain ${"%.1f".format(agc.gain)}")
            }
            maxQ8 = 0; bestScore = 0f; tracedAt = now
          }
          val n = rec.read(pcm, 0, READ_BYTES)
          if (n < 0) return Outcome.Ended("read error $n")
          // Buffer the raw pre-AGC audio and level it for the tick, before the in-place gain below.
          if (monitor != null) { monitor.ring.append(pcm, n); tickLevel = tickLevel.add(pcm, n) }
          preAgcWindow = preAgcWindow.add(pcm, n)
          nogapBuffer?.feedPreroll(pcm, n)
          verifierRing?.append(pcm, n)
          level = level?.add(pcm, n)?.let { if (it.complete) { Log.i(TAG, it.describe()); null } else it }
          for (offset in 0..n - CHUNK_BYTES step CHUNK_BYTES) {
            agc = agc.apply(pcm, offset, CHUNK_BYTES)
            if (!frontend.process(pcm, offset, features)) continue
            val q8 = model.push(features) ?: continue
            score = score.next(q8)
            if (q8 > maxQ8) maxQ8 = q8
            if (score.mean > bestScore) bestScore = score.mean
            if (monitor != null) {
              if (WakeMonitorPlan.isRisingEdge(prevMean, score.mean)) {
                val wall = System.currentTimeMillis()
                Log.i(TAG, "WAKE MONITOR would-fire: score=${"%.2f".format(score.mean)} " +
                    "gain=${"%.1f".format(agc.gain)} t=$wall")
                monitor.saveSnippet(score.mean, agc.gain, wall, wakeWordLabel)
              }
              if (score.triggered && !wasTriggered) {
                // Log what the fire gate WOULD have decided; the handoff is still suppressed in monitor mode. This lets
                // the trial measure the gate's effect (post-gate), not just the raw model.
                when (val gate = WakeFireGate.decide(preAgcWindow.dbfs, agc.gain, score.mean)) {
                  WakeFireGate.Decision.Fire -> Log.i(TAG, "WAKE MONITOR: gate would allow, handoff suppressed " +
                      "(gain ${"%.1f".format(agc.gain)}, " +
                      "rms ${preAgcWindow.dbfs?.let { "%.1f".format(it) } ?: "silent"} dBFS, " +
                      "score ${"%.2f".format(score.mean)})")
                  is WakeFireGate.Decision.Reject ->
                      Log.i(TAG, "WAKE MONITOR: gate would reject (${gate.reason}), handoff suppressed")
                }
                // Measure the stage-2 verifier in the dry run too: score the trigger window and log pass/fail (the
                // handoff stays suppressed). Lets the owner see whether stage 2 separates real wakes from false fires.
                if (verifier != null && verifierRing != null) {
                  val vScore = verifier.score(verifierWindow(verifierRing))
                  Log.i(TAG, "WAKE MONITOR verifier: ${if (vScore >= verifier.threshold) "pass" else "fail"} " +
                      "(score ${"%.3f".format(vScore)}, threshold ${"%.3f".format(verifier.threshold)})")
                }
              }
              wasTriggered = score.triggered
              prevMean = score.mean
              // Never hand off in monitor mode: keep listening so the whole conversation is measured.
            } else if (score.triggered) {
              // Orthogonal false-fire gate runs FIRST: a model trigger only hands off when the UNAMPLIFIED input was
              // loud/close, not quiet ambient the AGC amplified up. Decided once per trigger burst (rising edge).
              if (!gatePrevTriggered) {
                when (val gate = WakeFireGate.decide(preAgcWindow.dbfs, agc.gain, score.mean)) {
                  WakeFireGate.Decision.Fire -> {
                    // Stage-2 confirmation: a personal verifier (if staged) must agree the owner said the wake word,
                    // else the fire is dropped and we keep listening. No verifier staged -> confirmed as before.
                    val vScore = if (verifier != null && verifierRing != null)
                      verifier.score(verifierWindow(verifierRing)) else null
                    when (val verdict = WakeVerifyGate.decide(vScore, verifier?.threshold ?: 1.0)) {
                      WakeVerifyGate.Decision.Confirm -> {
                        Log.i(TAG, "WAKE gate: allowed (gain ${"%.1f".format(agc.gain)}, " +
                            "rms ${preAgcWindow.dbfs?.let { "%.1f".format(it) } ?: "silent"} dBFS, " +
                            "score ${"%.2f".format(score.mean)}, " +
                            "verifier ${vScore?.let { "%.3f".format(it) } ?: "off"})")
                        // Passed both stages: snapshot the pre-roll and hand the zero-gap buffer off to Jarvis.
                        nogapBuffer?.trigger()
                        events.onWake(SystemClock.uptimeMillis(), score.mean)
                        bridge(rec, pcm, nogapBuffer)
                        return Outcome.Reported
                      }
                      is WakeVerifyGate.Decision.Reject -> Log.i(TAG, "WAKE verifier: rejected " +
                          "(score ${"%.3f".format(verdict.score)} < threshold ${"%.3f".format(verdict.threshold)}), " +
                          "kept listening")
                    }
                  }
                  is WakeFireGate.Decision.Reject -> Log.i(TAG, "WAKE gate: rejected (${gate.reason})")
                }
              }
              gatePrevTriggered = true
            } else {
              gatePrevTriggered = false
            }
          }
        }
        return Outcome.Ended("stopped")
      } finally {
        pcm.fill(0)
      }
    }

    /**
     * The warm-mic bridge after a wake: keep the input running until [stop] — Jarvis's own recording went live — or
     * [BRIDGE_MS]. Jarvis's card is the top app by then, so Android gives *it* the audio; its recorder attaches to a
     * running input instead of waking the audio HAL from standby (~250 ms on Family), which is most of
     * wake-to-listening.
     *
     * For the zero-gap handoff ([nogap] present) this audio — the command spoken right after the wake word, which
     * used to be read and discarded — is buffered into [buffer] (capped) and written out for Jarvis at the end. With
     * no sink it is still read and discarded, exactly as before.
     */
    private fun bridge(rec: AudioRecord, pcm: ByteArray, buffer: NogapBuffer?) {
      val end = SystemClock.uptimeMillis() + BRIDGE_MS
      while (live && SystemClock.uptimeMillis() < end && buffer?.full() != true) {
        val n = rec.read(pcm, 0, READ_BYTES)
        if (n < 0) break
        buffer?.feedCommand(pcm, n)
        pcm.fill(0)
      }
      if (buffer != null) {
        // Only forward audio that actually holds a command. A bare "Hey Jarvis" leaves ~880 ms of silence/room noise
        // on the bridge; forwarding it makes Gemini transcribe noise into a nonsense word and answer it. When the
        // command region is silent we send nothing (the handoff file stays deleted), so Jarvis just opens and listens.
        val prefix = buffer.speechPrefix()
        if (prefix.isEmpty()) {
          Log.i(TAG, "nogap: prefix silent, skipping")
        } else {
          Log.i(TAG, "nogap: prefix has speech, forwarding ${NogapPlan.msForBytes(prefix.size)}ms")
          nogap?.write(prefix)
        }
      }
    }

    private fun report(outcome: Outcome) {
      live = false
      when (outcome) {
        Outcome.Reported -> Unit
        is Outcome.Ended -> events.onEnded(outcome.reason)
      }
    }
  }

  private sealed interface Outcome {
    /** A wake, already reported from the capture thread. */
    data object Reported : Outcome
    data class Ended(val reason: String) : Outcome
  }

  private var current: Session? = null
  private var thread: Thread? = null

  /** Main thread: true while a session is capturing (or about to). */
  val active: Boolean get() = current?.live == true

  /** Main thread. Starts listening unless a session is already live. */
  fun start() {
    if (active) return
    val session = Session(thread)
    current = session
    thread = Thread(session, "hearthpane-wake").apply { isDaemon = true; start() }
  }

  /**
   * Main thread. Stops at once: the blocked read returns and the capture thread releases the mic. The recorder's
   * stop is a call into the audio server that took 41–47 ms on Family; it runs on [stopper], so Home leaving the
   * screen (Settings opening, for one) never waits on it. The capture thread ends within one 30 ms read anyway.
   */
  fun stop() {
    val session = current ?: return
    current = null
    session.live = false
    val record = session.record ?: return
    stopper.execute { runCatching { record.stop() } }
  }

  @SuppressLint("MissingPermission") // WakePolicy only listens with RECORD_AUDIO granted.
  private fun open(): AudioRecord? {
    val min = AudioRecord.getMinBufferSize(MicroFrontend.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT)
    val rec = runCatching {
      AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, MicroFrontend.SAMPLE_RATE,
          AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, BUFFER_BYTES))
    }.getOrNull() ?: return null
    if (rec.state == AudioRecord.STATE_INITIALIZED) return rec
    rec.release()
    return null
  }

  /**
   * Switch OFF the platform's own AGC effect on [sessionId], if the board exposes an attachable one, and log whether
   * it attached. Android does not guarantee that VOICE_RECOGNITION disables hardware AGC, so we ask explicitly; many
   * boards (likely this Portal's) have no attachable effect, in which case this is a logged no-op. The caller releases
   * the returned control at session end. Never throws into the capture thread; numbers/flags only, never audio.
   */
  private fun disableHardwareAgc(sessionId: Int): AutomaticGainControl? = runCatching {
    if (!AutomaticGainControl.isAvailable()) {
      Log.i(TAG, "hardware AGC: not available on this board; relying on gain cap + energy gate")
      return null
    }
    val control = AutomaticGainControl.create(sessionId) ?: run {
      Log.i(TAG, "hardware AGC: could not attach; relying on gain cap + energy gate")
      return null
    }
    control.setEnabled(false)
    Log.i(TAG, "hardware AGC: attached, requested disable (enabled=${control.enabled})")
    control
  }.getOrElse {
    Log.i(TAG, "hardware AGC: attach failed (${it.javaClass.simpleName}); relying on gain cap + energy gate")
    null
  }

  /**
   * The verifier's input window: the most recent ~1.5 s of raw pre-AGC PCM from [ring], as 16 kHz float samples in
   * [-1, 1], left-padded with silence when the ring has not filled yet (e.g. a fire within the first 1.5 s). The ring
   * is capped at exactly [VerifierFeatures.WIN] samples, so this is "the 1.5 s ending at the trigger."
   */
  private fun verifierWindow(ring: MonitorRing): FloatArray {
    val pcm = ring.snapshot()
    val samples = pcm.size / BYTES_PER_SAMPLE
    val out = FloatArray(VerifierFeatures.WIN)
    val base = VerifierFeatures.WIN - samples // left-pad with silence if under-filled
    for (i in 0 until samples) {
      val lo = pcm[2 * i].toInt() and 0xFF
      val hi = pcm[2 * i + 1].toInt() // sign-extended high byte
      out[base + i] = ((hi shl 8) or lo) / 32768f
    }
    return out
  }

  private companion object {
    /** 16-bit mono PCM. */
    const val BYTES_PER_SAMPLE = 2
    /** One daemon thread for recorder stops, off the main thread (see [stop]). */
    val stopper: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
      Thread(task, "hearthpane-wake-stop").apply { isDaemon = true }
    }
    const val TAG = "HearthpaneWake"
    const val CHUNK_BYTES = 2 * MicroFrontend.STEP // 10 ms
    const val READ_BYTES = 3 * CHUNK_BYTES // 30 ms: one model step per read, ~33 wakeups a second
    const val BUFFER_BYTES = 8 * READ_BYTES // 240 ms of slack so a busy moment never drops audio
    const val JOIN_MS = 1_000L
    const val BRIDGE_MS = 1_500L
    const val TRACE_MS = 1_000L
    const val TRACE_MIN_Q8 = 25
  }
}
