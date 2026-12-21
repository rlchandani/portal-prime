/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.immortal.launcher.jarvis.wake.monitor.WakeMonitor
import com.immortal.launcher.jarvis.wake.monitor.WakeMonitorPlan
import java.nio.FloatBuffer

/**
 * The production-grade, FREE, fully-offline **openWakeWord** "hey jarvis" wake engine: a drop-in
 * alternative to the data-starved custom microWakeWord [WakeMic]. It emits the SAME wake signal
 * ([Listener.onWake] with an uptime timestamp and a score in [0, 1]) so it plugs into
 * [HearthpaneWake]'s existing Jarvis-open path unchanged, behind the default-OFF
 * [OpenWakeWordWakeConfig] flag. No key, no network, no phone-home.
 *
 * Pipeline (ONNX Runtime, three bundled models under `assets/wake/openwakeword/`, CC BY-NC-SA 4.0 —
 * see that dir's NOTICE.md): 16 kHz mono PCM → an Alexa-style **AGC** amplitude-leveling stage (see
 * loop()) → stage-1 **melspectrogram** → a rolling 76-frame mel
 * window → stage-2 Google **speech_embedding** (96-d) → a rolling 16-embedding window → stage-3
 * **hey_jarvis_v0.1** classifier → a per-step score thresholded at [threshold]. Ported from the
 * proven `github.com/msnilsen/openwakeword-android` reference (Apache-2.0 code); constants and tensor
 * shapes match openWakeWord's own streaming inference.
 *
 * Mic ownership: this owns its own [AudioRecord] (VOICE_RECOGNITION, 16 kHz mono) on one capture
 * thread, exactly as [WakeMic] does — so it is the sole wake mic while active and [HearthpaneWake]
 * runs it XOR [WakeMic], never both.
 *
 * Warm-mic bridge / zero-gap handoff: on a fire this keeps the mic running for up to
 * [NogapPlan.BRIDGE_MS], reading the command the person is still speaking into a [NogapBuffer]
 * (pre-roll snapshot + command), then hands the trimmed speech prefix to [nogap] so Jarvis can play
 * "Hey Jarvis <command>" into Gemini ahead of its own live mic — mirroring [WakeMic]'s bridge so the
 * command spoken in one breath after the wake word is not lost. CRITICAL: the buffer is fed the RAW
 * pre-AGC PCM (the [frame] bytes before the AGC gain below is applied), never the gained audio —
 * forwarding gained audio would double-AGC against Jarvis's own capture front-end. With no [nogap]
 * sink (or in monitor mode) the bridge still keeps the mic warm for latency but replays nothing.
 * Audio never leaves this class; nothing is logged or stored except the monitor snippets below.
 *
 * When a [monitor] is supplied the engine runs in dry-run measurement mode: the pipeline is
 * unchanged but a detection NEVER fires — instead the per-second score envelope is logged and a short
 * raw PCM snippet is saved on each low-probe crossing ([WakeMonitorPlan]), so recall / false-fire can
 * be measured on-device without ever opening Jarvis.
 */
internal class OpenWakeWordWake private constructor(
    private val context: Context,
    private val threshold: Float,
    private val monitor: WakeMonitor?,
    private val wakeWordLabel: String,
    private val nogap: WakeMic.Nogap?,
    private val listener: Listener,
    /**
     * Stage 2 (2026-12-05): the owner's verifier must agree before a fire opens Jarvis. A false wake scored 0.86 — inside
     * the owner's own 0.85–0.89 — so no threshold could separate them. Null = stage 1 only. [enforce] false = shadow:
     * score and log every fire, block nothing.
     */
    private val verifier: WakeVerifier? = null,
    private val enforce: Boolean = true,
    /**
     * The livekit-wakeword scorer ([LiveKitScorer]) instead of the openWakeWord mel → embedding → head chain, chosen per
     * Portal (fleet `wake_engine livekit`). Same capture, fire, near-miss, verifier and hand-off logic either way.
     */
    private val livekit: LiveKitScorer? = null,
    /**
     * Stage 3 (frozen "S6", 2026-12-11: 0 false accepts in 71 h of this household's audio): built on the capture thread
     * (model + enrollment are ~30 MB), scored on the 1.5 s ending at stage 1's PEAK as in the validated prototype.
     * [speakerEnforce] false = shadow: score and log every fire, block nothing.
     */
    private val speakerFactory: (() -> SpeakerVerifier?)? = null,
    private val speakerEnforce: Boolean = true,
) {
  @Volatile private var speaker: SpeakerVerifier? = null
  /** A stage-1 crossing waiting for its peak before the speaker check ([PEAK_WAIT_FRAMES] at most). */
  private var peakPending = false
  private var peakScore = 0f
  private var peakFrames = 0
  private var peakWindow: FloatArray? = null
  /** The last [VerifierFeatures.WIN] raw samples (pre-gain, as the verifier was trained), for the stage-2 check. */
  private val verifierRing = if (verifier != null || speakerFactory != null) FloatArray(VerifierFeatures.WIN) else null
  private var verifierPos = 0
  /** The wake signal, shaped like [WakeMic.Events] so [HearthpaneWake] can consume either engine. */
  interface Listener {
    /** A wake was heard at [uptimeMs] ([SystemClock.uptimeMillis]) with [score] in [0, 1]. */
    fun onWake(uptimeMs: Long, score: Float)

    /** The engine stopped unexpectedly ([reason] is for the log, no audio). */
    fun onEnded(reason: String)

    /** A score bump that peaked at [peak] below the threshold and passed ([WakeNearMiss]); a number only. */
    fun onNearMiss(peak: Float) = Unit

    /** Stage 1 crossed the threshold; the peak follow and speaker check are about to run. Capture thread. */
    fun onCandidate() = Unit

    /** Stage 2 rejected a fire of [score] (verifier [verifierScore]); numbers only. */
    fun onVerifierReject(score: Float, verifierScore: Double) = Unit

    /**
     * Stage 3 passed [match] clearly enough to adopt ([SpeakerProfiles.adoptable]); [window] is the scored 1.5 s, kept
     * in memory only. Called on the capture thread just before [onWake] for the same fire.
     */
    fun onSpeakerAdoptable(match: SpeakerMatch, window: FloatArray) = Unit
  }

  // ONNX sessions are built lazily on the capture thread (first start) and kept across start/stop,
  // since start/stop serialise (stop joins the thread). They are freed only in [delete].
  @Volatile private var ortEnv: OrtEnvironment? = null
  @Volatile private var melSession: OrtSession? = null
  @Volatile private var embedSession: OrtSession? = null
  @Volatile private var wakeSession: OrtSession? = null
  private var wakeInputName: String = DEFAULT_WAKE_INPUT

  @Volatile private var running = false
  private var thread: Thread? = null
  private var lastFireUptimeMs = 0L
  private val nearMiss = WakeNearMiss()

  /** Main thread: true while the capture thread is listening (or about to). */
  val active: Boolean get() = running

  /** Main thread. Starts listening unless a session is already live. Idempotent. */
  fun start() {
    if (running) return
    running = true
    thread = Thread(::run, "hearthpane-oww").apply { isDaemon = true; start() }
  }

  /** Main thread. Stops at once: the blocked read returns and the capture thread releases the mic. Idempotent. */
  fun stop() {
    if (!running) return
    running = false
    thread?.let { runCatching { it.join(JOIN_MS) } }
    thread = null
  }

  /**
   * Implicit enrollment, on a worker thread (never the capture thread): pad [window] like an enrollment take, embed the
   * copies with the live model, append them to person [id] ([SpeakerProfiles.adopt], cap and oldest-out there),
   * persist, and swap the live profiles. Only embeddings are stored. Returns the new profiles, or null (no speaker
   * check loaded, the person was forgotten meanwhile, or any failure: logged, nothing changed).
   */
  fun adoptSpeaker(id: String, window: FloatArray): SpeakerProfiles? {
    val sv = speaker ?: return null
    return runCatching {
      val noise = SpeakerAssets.noise(context)
      val copies = SpeakerAugment.augment(window, sv.profiles.nextSlot(id), noise)
      val rows = copies.map { c -> sv.embedOffThread(c)?.let { e -> DoubleArray(e.size) { e[it].toDouble() } } ?: error("closed") }
      SpeakerProfileStore.update(context) { cur ->
        val now = cur ?: error("no profiles staged")
        check(now.person(id) != null) { "person no longer enrolled" }
        now.adopt(id, rows)
      }?.also { sv.profiles = it }
    }.onFailure { Log.w(TAG, "stage 3: wake not adopted: ${it.message}") }.getOrNull()
  }

  /** Stop and free the native ONNX sessions. The instance is unusable afterwards. */
  fun delete() {
    stop()
    closeSessions()
  }

  // ------------------------------------------------------------------ capture thread

  private fun run() {
    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
    try {
      if (!ensureModels()) return report("models unavailable")
      if (speakerFactory != null && speaker == null) {
        speaker = speakerFactory.invoke()
        Log.i(TAG, if (speaker != null) "stage 3: speaker check ${if (speakerEnforce) "enforcing" else "shadow"}"
            else "stage 3: no speaker enrollment staged; stage 1 only")
      }
      val record = openRecord() ?: return report("mic unavailable")
      try {
        loop(record)
      } finally {
        runCatching { record.stop() }
        record.release()
      }
    } catch (e: Throwable) {
      // UnsatisfiedLinkError (no native lib) is an Error, not an Exception: still just "unavailable".
      Log.w(TAG, "openWakeWord capture failed: ${e.javaClass.simpleName}")
      report("capture error")
    }
  }

  private fun loop(record: AudioRecord) {
    record.startRecording()
    if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) return report("mic busy")

    // Streaming state, all local to this capture session (reset on every start).
    val rawBuffer = FloatArray(SAMPLE_RATE * RAW_BUFFER_SECONDS)
    var rawWritePos = 0
    var rawTotalWritten = 0L
    val melBuffer = ArrayList<FloatArray>(MEL_BUFFER_MAX).apply {
      repeat(MEL_WINDOW_FRAMES) { add(FloatArray(MEL_BINS) { 1f }) }
    }
    val featureBuffer = ArrayList<FloatArray>(FEATURE_BUFFER_MAX).apply {
      repeat(FEATURE_WINDOW) { add(FloatArray(EMBEDDING_DIM)) }
    }
    var predictionCount = 0

    val frame = ShortArray(FRAME_SAMPLES)
    val frameBytes = if (monitor != null) ByteArray(FRAME_SAMPLES * BYTES_PER_SAMPLE) else null
    // Zero-gap handoff: buffer the RAW pre-AGC pre-roll (and, after a fire, the warm-mic command) for Jarvis. Null off
    // or in monitor mode (which never hands off). Its own reused byte scratch so the audio thread never allocates.
    val nogapBuffer = if (nogap != null) NogapBuffer() else null
    val nogapRawBytes = if (nogap != null) ByteArray(FRAME_SAMPLES * BYTES_PER_SAMPLE) else null
    var appliedGain = UNITY_GAIN // smoothed AGC gain carried across frames (see AGC note below)
    var prevScore = 0f
    var tickMax = 0f
    var tracedAt = SystemClock.uptimeMillis()
    monitor?.onSessionStart(System.currentTimeMillis())
    livekit?.reset() // each listening session starts from the warmed-up state, as the reference does
    WakeCpu.onSessionStart()

    try {
      while (running) {
        val read = record.read(frame, 0, FRAME_SAMPLES)
        if (read < 0) return report("read error $read")
        WakeCpu.onCaptureFrame()
        if (read != FRAME_SAMPLES) continue

        // Buffer the RAW pre-AGC pre-roll for the zero-gap handoff, BEFORE the in-place gain below. Feeding gained
        // audio here would double-AGC against Jarvis's own front-end, so the untouched [frame] bytes are used.
        if (nogapBuffer != null && nogapRawBytes != null) {
          nogapBuffer.feedPreroll(rawToLittleEndian(frame, read, nogapRawBytes), read * BYTES_PER_SAMPLE)
        }

        // --- AGC / input leveling (the real recall fix) -----------------------------------------
        // openWakeWord was trained on uniform-level synthetic clips, so quiet far-field speech reaches
        // stage 1 too softly and scores low. Like an Alexa-style capture front-end we level the raw PCM
        // amplitude BEFORE the melspectrogram: lift frames that carry speech toward a target RMS, leave
        // near-silent frames alone (so room hum is NOT amplified into false wakes), smooth the gain so it
        // does not pump, and hard-limit to the 16-bit range so no clipping distortion reaches the model.
        // Only the amplitude of the stage-1 input changes; the mel/embedding/classifier stages and all
        // window sizes are untouched. Constants below are sane starting values and are tunable on-device.
        verifierRing?.let { ring ->
          for (i in 0 until FRAME_SAMPLES) { ring[verifierPos] = frame[i] / PCM_SCALE; verifierPos = (verifierPos + 1) % ring.size }
        }
        val livekitScore = livekit?.step(FloatArray(FRAME_SAMPLES) { frame[it] / PCM_SCALE })
        val rms = frameRms(frame)
        val targetGain = if (rms >= NOISE_FLOOR_RMS) minOf(MAX_GAIN, TARGET_RMS / rms) else UNITY_GAIN
        appliedGain = GAIN_SMOOTHING * appliedGain + (1f - GAIN_SMOOTHING) * targetGain
        // AGC DISABLED: with the (now-correct) normalized mel input, amplifying the audio clips at ±1.0 and pushes it out
        // of the classifier's trained distribution — measured: "Hey Jarvis" peak 0.14 (AGC off) vs 0.0002 (AGC on). Stock
        // openWakeWord and the reference port apply no AGC. Gain still computed above but forced to unity, pending a
        // per-model re-tune if far-field recall needs leveling later.
        appliedGain = UNITY_GAIN
        val gained = FloatArray(FRAME_SAMPLES) {
          (frame[it].toFloat() * appliedGain).coerceIn(SAMPLE_FLOOR, SAMPLE_CEIL)
        }

        // The dry-run monitor must see exactly what the model sees, so it records the GAINED PCM.
        if (monitor != null && frameBytes != null) monitor.ring.append(toLittleEndian(gained, frameBytes), frameBytes.size)

        val score: Float = if (livekitScore != null) livekitScore else {
        for (v in gained) {
          rawBuffer[rawWritePos] = v
          rawWritePos = (rawWritePos + 1) % rawBuffer.size
        }
        rawTotalWritten += FRAME_SAMPLES
        if (rawTotalWritten < FRAME_SAMPLES + MEL_CONTEXT_SAMPLES) continue

        val audioSlice = lastSamples(rawBuffer, rawWritePos, rawTotalWritten, FRAME_SAMPLES + MEL_CONTEXT_SAMPLES)
        val melFrames = computeMel(audioSlice) ?: continue
        melBuffer.addAll(melFrames)
        while (melBuffer.size > MEL_BUFFER_MAX) melBuffer.removeAt(0)
        if (melBuffer.size < MEL_WINDOW_FRAMES) continue

        val embedding = computeEmbedding(melBuffer.subList(melBuffer.size - MEL_WINDOW_FRAMES, melBuffer.size))
            ?: continue
        featureBuffer.add(embedding)
        while (featureBuffer.size > FEATURE_BUFFER_MAX) featureBuffer.removeAt(0)
        if (featureBuffer.size < FEATURE_WINDOW) continue

        // The first few predictions run on a half-filled embedding window and are unreliable (openWakeWord skips them).
        if (++predictionCount <= SKIP_INITIAL_PREDICTIONS) continue

        classify(featureBuffer.subList(featureBuffer.size - FEATURE_WINDOW, featureBuffer.size))
        }
        if (score > tickMax) tickMax = score

        val now = SystemClock.uptimeMillis()
        if (monitor == null) nearMiss.feed(score, threshold)?.let { peak ->
          Log.i(TAG, "openWakeWord near-miss: peak=${"%.2f".format(peak)}")
          listener.onNearMiss(peak)
        }
        if (monitor != null) {
          if (now - tracedAt >= TRACE_MS) {
            Log.i(TAG, "WAKE MONITOR tick (openWakeWord): maxScore=${"%.2f".format(tickMax)}")
            tickMax = 0f; tracedAt = now
          }
          if (WakeMonitorPlan.isRisingEdge(prevScore, score)) {
            val wall = System.currentTimeMillis()
            Log.i(TAG, "WAKE MONITOR would-fire (openWakeWord): score=${"%.2f".format(score)} gain=${"%.2f".format(appliedGain)} t=$wall")
            monitor.saveSnippet(score, appliedGain, wall, wakeWordLabel)
          }
          prevScore = score
          // Never fire in monitor mode: keep listening so the whole conversation is measured.
        } else if (peakPending) {
          // Follow the crossing to its peak, then check the speaker on the 1.5 s ending there (the validated window).
          val ring = verifierRing
          if (score > peakScore && peakFrames < PEAK_WAIT_FRAMES && ring != null) {
            peakScore = score; peakFrames++; peakWindow = orderedWindow(ring, verifierPos); continue
          }
          peakPending = false
          lastFireUptimeMs = now
          val sv = speaker
          val window = peakWindow
          val match = if (sv != null && window != null) runCatching { sv.match(window) }.getOrNull() else null
          if (sv != null && window != null && match != null) {
            val pass = match.accepted
            Log.i(TAG, "stage 3 speaker: ${if (pass) "pass" else "reject"} (peak ${"%.2f".format(peakScore)}, " +
                "speaker ${"%.3f".format(match.score)} / ${"%.3f".format(match.threshold)}" +
                "${match.runnerUp?.let { ", next ${"%.3f".format(it)}" } ?: ""}${if (speakerEnforce) "" else ", shadow"})")
            if (!pass) listener.onVerifierReject(peakScore, match.score)
            if (!pass && speakerEnforce) continue
            if (pass && SpeakerProfiles.adoptable(match)) listener.onSpeakerAdoptable(match, window)
          }
          Log.i(TAG, "openWakeWord fire: score=${"%.2f".format(peakScore)}")
          // The command starts around the stage-1 crossing, not at this (later) fire: the crossing frame, the peak
          // frames and this frame are already in the pre-roll; one more frame back for the end of "Jarvis".
          nogapBuffer?.trigger(commandBackBytes = (peakFrames + COMMAND_ANCHOR_EXTRA_FRAMES) * FRAME_SAMPLES * BYTES_PER_SAMPLE)
          listener.onWake(now, peakScore)
          bridge(record, frame, nogapBuffer, nogapRawBytes)
          return report("stopped")
        } else if (score >= threshold && now - lastFireUptimeMs > DEBOUNCE_MS && speaker != null && verifierRing != null) {
          nearMiss.clear()
          peakPending = true; peakScore = score; peakFrames = 0; peakWindow = orderedWindow(verifierRing, verifierPos)
          listener.onCandidate() // let Jarvis warm up while the peak follow + speaker check run
        } else if (score >= threshold && now - lastFireUptimeMs > DEBOUNCE_MS) {
          nearMiss.clear()
          lastFireUptimeMs = now
          val vScore = verifier?.let { v -> verifierRing?.let { v.score(orderedWindow(it, verifierPos)) } }
          if (verifier != null && vScore != null) {
            val pass = vScore >= verifier.threshold
            Log.i(TAG, "openWakeWord verifier: ${if (pass) "pass" else "reject"} (score ${"%.2f".format(score)}, " +
                "verifier ${"%.3f".format(vScore)} / ${"%.3f".format(verifier.threshold)}${if (enforce) "" else ", shadow"})")
            if (!pass) listener.onVerifierReject(score, vScore)
            if (!pass && enforce) continue // not the owner's "Hey Jarvis": keep listening, Jarvis stays closed
          }
          Log.i(TAG, "openWakeWord fire: score=${"%.2f".format(score)}")
          // Snapshot the pre-roll as the start of the utterance, report the wake, then keep the mic warm and capture
          // the command the person is still speaking (the warm-mic bridge). The session ends when the bridge does.
          nogapBuffer?.trigger()
          listener.onWake(now, score)
          bridge(record, frame, nogapBuffer, nogapRawBytes)
          return report("stopped")
        }
      }
      report("stopped")
    } finally {
      frame.fill(0)
      frameBytes?.fill(0)
    }
  }

  /**
   * The warm-mic bridge after a wake, mirroring [WakeMic]'s: keep reading the mic until [stop] ([HearthpaneWake]
   * releases us the moment Jarvis's card is really recording) or [NogapPlan.BRIDGE_MS], so Jarvis attaches to a
   * running input HAL instead of cold-starting it. With a [buffer] the command audio is captured (RAW pre-AGC, via
   * [scratch]) and the trimmed speech prefix handed to [nogap]; a bare wake word with only silence after it forwards
   * nothing, so Gemini never transcribes room noise into a nonsense request. With no sink the audio is read and
   * discarded, exactly keeping the mic warm.
   */
  private fun bridge(record: AudioRecord, frame: ShortArray, buffer: NogapBuffer?, scratch: ByteArray?) {
    val end = SystemClock.uptimeMillis() + NogapPlan.BRIDGE_MS
    while (running && SystemClock.uptimeMillis() < end && buffer?.full() != true) {
      val n = record.read(frame, 0, FRAME_SAMPLES)
      if (n < 0) break
      if (buffer != null && scratch != null && n > 0) {
        buffer.feedCommand(rawToLittleEndian(frame, n, scratch), n * BYTES_PER_SAMPLE)
      }
      frame.fill(0)
    }
    if (buffer != null) {
      val prefix = buffer.speechPrefix()
      if (prefix.isEmpty()) {
        Log.i(TAG, "nogap: prefix silent, skipping (openWakeWord)")
      } else {
        Log.i(TAG, "nogap: prefix has speech, forwarding ${NogapPlan.msForBytes(prefix.size)}ms (openWakeWord)")
        nogap?.write(prefix)
      }
    }
  }

  /** Pack the first [samples] RAW 16-bit mono [frame] samples into little-endian [dest] bytes. No AGC, no copy. */
  private fun rawToLittleEndian(frame: ShortArray, samples: Int, dest: ByteArray): ByteArray {
    for (i in 0 until samples) {
      val v = frame[i].toInt()
      dest[2 * i] = (v and 0xFF).toByte()
      dest[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
    }
    return dest
  }

  /** Report the capture outcome once. [HearthpaneWake] ignores "stopped" (a clean stop) and retries any other reason. */
  private fun report(reason: String) {
    running = false
    listener.onEnded(reason)
  }

  // ------------------------------------------------------------------ models

  private fun ensureModels(): Boolean {
    if (wakeSession != null) return true
    return try {
      val env = OrtEnvironment.getEnvironment()
      val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1) }
      melSession = env.createSession(loadAsset(MEL_ASSET), opts)
      embedSession = env.createSession(loadAsset(EMBED_ASSET), opts)
      val wake = env.createSession(loadAsset(WAKE_ASSET), opts)
      wakeInputName = wake.inputNames.firstOrNull() ?: DEFAULT_WAKE_INPUT
      wakeSession = wake
      ortEnv = env
      Log.i(TAG, "openWakeWord models loaded (threshold ${"%.2f".format(threshold)}, wake input '$wakeInputName')")
      true
    } catch (e: Throwable) {
      Log.w(TAG, "could not load openWakeWord models: ${e.message ?: e.javaClass.simpleName}")
      closeSessions()
      false
    }
  }

  private fun closeSessions() {
    runCatching { livekit?.close() }
    runCatching { speaker?.close() }; speaker = null
    runCatching { wakeSession?.close() }
    runCatching { embedSession?.close() }
    runCatching { melSession?.close() }
    runCatching { ortEnv?.close() }
    wakeSession = null; embedSession = null; melSession = null; ortEnv = null
  }

  private fun loadAsset(name: String): ByteArray = context.assets.open(name).use { it.readBytes() }

  // ------------------------------------------------------------------ ONNX inference

  /** Stage 1: raw 16-bit PCM (as float magnitudes, NOT normalised) → mel frames, with openWakeWord's `/10 + 2` scaling. */
  private fun computeMel(audio: FloatArray): List<FloatArray>? {
    val env = ortEnv ?: return null
    val session = melSession ?: return null
    // The melspectrogram ONNX model expects audio NORMALIZED to [-1, 1], not raw int16 magnitudes (±32768). Feeding the
    // raw range made the mel + embeddings land far outside the classifier's trained distribution → a flat ~0 score for
    // every utterance (measured: "Hey Jarvis" 0.0003 raw vs 0.14 normalized). Matches the working openWakeWord Android
    // reference port (Re-MENTIA/openwakeword-android-kt), which divides the mic shorts by 32768.
    val norm = FloatArray(audio.size) { audio[it] / 32768f }
    return OnnxTensor.createTensor(env, FloatBuffer.wrap(norm), longArrayOf(1, norm.size.toLong())).use { input ->
      session.run(mapOf(MEL_INPUT to input)).use { result ->
        val output = result[0] as OnnxTensor
        val shape = output.info.shape // [1, 1, T, 32]
        val flat = output.floatBuffer
        val frames = shape[2].toInt()
        val bins = shape[3].toInt()
        ArrayList<FloatArray>(frames).apply {
          for (f in 0 until frames) add(FloatArray(bins) { b -> flat.get(f * bins + b) / 10f + 2f })
        }
      }
    }
  }

  /** Stage 2: a 76-frame mel window → one 96-d speech embedding. */
  private fun computeEmbedding(window: List<FloatArray>): FloatArray? {
    val env = ortEnv ?: return null
    val session = embedSession ?: return null
    val flat = FloatArray(MEL_WINDOW_FRAMES * MEL_BINS)
    for (i in 0 until MEL_WINDOW_FRAMES) System.arraycopy(window[i], 0, flat, i * MEL_BINS, MEL_BINS)
    return OnnxTensor.createTensor(env, FloatBuffer.wrap(flat),
        longArrayOf(1, MEL_WINDOW_FRAMES.toLong(), MEL_BINS.toLong(), 1)).use { input ->
      session.run(mapOf(EMBED_INPUT to input)).use { result ->
        val buf = (result[0] as OnnxTensor).floatBuffer
        FloatArray(EMBEDDING_DIM) { buf.get(it) }
      }
    }
  }

  /** Stage 3: a 16-embedding window → the "hey jarvis" score in [0, 1]. */
  private fun classify(window: List<FloatArray>): Float {
    val env = ortEnv ?: return 0f
    val session = wakeSession ?: return 0f
    val flat = FloatArray(FEATURE_WINDOW * EMBEDDING_DIM)
    for (i in 0 until FEATURE_WINDOW) System.arraycopy(window[i], 0, flat, i * EMBEDDING_DIM, EMBEDDING_DIM)
    return OnnxTensor.createTensor(env, FloatBuffer.wrap(flat),
        longArrayOf(1, FEATURE_WINDOW.toLong(), EMBEDDING_DIM.toLong())).use { input ->
      session.run(mapOf(wakeInputName to input)).use { result ->
        (result[0] as OnnxTensor).floatBuffer.get(0)
      }
    }
  }

  // ------------------------------------------------------------------ audio

  @SuppressLint("MissingPermission") // WakePolicy only starts an engine with RECORD_AUDIO granted.
  private fun openRecord(): AudioRecord? {
    val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (min == AudioRecord.ERROR || min == AudioRecord.ERROR_BAD_VALUE) return null
    val rec = runCatching {
      AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
          AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RECORD_BUFFER_BYTES))
    }.getOrNull() ?: return null
    if (rec.state == AudioRecord.STATE_INITIALIZED) return rec
    rec.release()
    return null
  }

  /** The most recent [n] samples from the raw ring, oldest-first, left-padded with silence when under-filled. */
  private fun lastSamples(ring: FloatArray, writePos: Int, totalWritten: Long, n: Int): FloatArray {
    val out = FloatArray(n)
    val available = minOf(n.toLong(), ring.size.toLong(), totalWritten).toInt()
    var readPos = (writePos - available + ring.size) % ring.size
    for (i in 0 until available) {
      out[n - available + i] = ring[readPos]
      readPos = (readPos + 1) % ring.size
    }
    return out
  }

  /** RMS amplitude of a 16-bit mono [frame] in raw PCM units [0, 32768), used to drive the AGC gain. */
  private fun frameRms(frame: ShortArray): Float {
    var sumSq = 0.0
    for (s in frame) {
      val v = s.toDouble()
      sumSq += v * v
    }
    return Math.sqrt(sumSq / frame.size).toFloat()
  }

  /**
   * Pack already-gained 16-bit-range mono [frame] samples into little-endian [dest] bytes for the
   * monitor ring. Values are pre-clamped to [SAMPLE_FLOOR, SAMPLE_CEIL]; rounded to the nearest int here.
   */
  private fun toLittleEndian(frame: FloatArray, dest: ByteArray): ByteArray {
    for (i in frame.indices) {
      val v = Math.round(frame[i]).coerceIn(SAMPLE_FLOOR.toInt(), SAMPLE_CEIL.toInt())
      dest[2 * i] = (v and 0xFF).toByte()
      dest[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
    }
    return dest
  }

  /** The ring unrolled oldest → newest (the verifier was trained on time-ordered windows). */
  private fun orderedWindow(ring: FloatArray, pos: Int): FloatArray =
      FloatArray(ring.size) { ring[(pos + it) % ring.size] }

  companion object {
    /** Steps (80 ms each) to wait for stage 1's peak after the crossing before the speaker check. */
    private const val PEAK_WAIT_FRAMES = 5
    /** Frames to anchor the command start before the fire beyond the peak-follow frames (see the fire). */
    private const val COMMAND_ANCHOR_EXTRA_FRAMES = 3
    /**
     * 1 s of AudioRecord buffer: the capture thread stops reading while the speaker check runs (~240 ms, more while
     * Jarvis warms up on the same CPU); the old 320 ms buffer could overflow and drop the command's first word.
     */
    private const val RECORD_BUFFER_BYTES = 32_000 // 1 s of 16 kHz mono 16-bit
    /** 16-bit PCM to [-1, 1], the verifier's training scale. */
    private const val PCM_SCALE = 32768f
    private const val TAG = "HearthpaneWake"

    // Pipeline constants — match openWakeWord's streaming inference (see class doc / msnilsen reference).
    private const val SAMPLE_RATE = 16_000
    private const val FRAME_SAMPLES = 1_280 // 80 ms per read / one prediction step
    private const val MEL_CONTEXT_SAMPLES = 480 // 160 * 3 mel-window overlap carried between reads
    private const val MEL_BINS = 32
    private const val MEL_WINDOW_FRAMES = 76 // mel frames the embedding model consumes at once
    private const val EMBEDDING_DIM = 96
    private const val FEATURE_WINDOW = 16 // embeddings the classifier consumes at once
    private const val MEL_BUFFER_MAX = 970
    private const val FEATURE_BUFFER_MAX = 120
    private const val SKIP_INITIAL_PREDICTIONS = 5
    private const val RAW_BUFFER_SECONDS = 10
    private const val BYTES_PER_SAMPLE = 2

    private const val JOIN_MS = 1_000L
    private const val TRACE_MS = 1_000L
    private const val DEBOUNCE_MS = 2_000L // minimum gap between fires, so one "hey jarvis" opens Jarvis once
    private const val UNITY_GAIN = 1.0f // the AGC resting gain: applied to silence/near-silent frames (no boost)

    // AGC / input-leveling constants (stage-1 amplitude only; see the AGC note in loop()). All tunable.
    // Working domain is raw 16-bit PCM magnitudes (samples arrive as Short.toFloat(), full scale 32768),
    // matching how computeMel() consumes the raw float PCM — NOT the normalized [-1, 1] range.
    private const val SAMPLE_CEIL = 32_767f // +full-scale hard limit (Short.MAX_VALUE) — prevents clipping distortion
    private const val SAMPLE_FLOOR = -32_768f // -full-scale hard limit (Short.MIN_VALUE)
    private const val TARGET_RMS = 3_000f // ~ -20.8 dBFS: a comfortable speech level to lift quiet far-field speech to
    private const val NOISE_FLOOR_RMS = 150f // ~ -46.8 dBFS: below this a frame is treated as silence/hum and NOT boosted
    private const val MAX_GAIN = 8f // +18 dB cap: enough to rescue quiet far-field speech without runaway boost of borderline frames
    private const val GAIN_SMOOTHING = 0.85f // per-frame (80 ms) exponential smoothing (~0.5 s time constant) so gain does not pump

    private const val ASSET_DIR = "wake/openwakeword"
    private const val MEL_ASSET = "$ASSET_DIR/melspectrogram.onnx"
    private const val EMBED_ASSET = "$ASSET_DIR/embedding_model.onnx"
    private const val WAKE_ASSET = "$ASSET_DIR/hey_jarvis_v0.1.onnx"
    private const val MEL_INPUT = "input"
    private const val EMBED_INPUT = "input_1"
    private const val DEFAULT_WAKE_INPUT = "onnx::Flatten_0"

    /**
     * Build the engine, or null when the bundled models are not present so the caller keeps the bundled detector
     * ([WakeMic]) — the cheap fallback gate. Session init itself is deferred to the capture thread on first [start].
     * [threshold] is clamped to a sane open interval. Never throws.
     */
    fun create(
        context: Context,
        threshold: Float,
        monitor: WakeMonitor?,
        wakeWordLabel: String,
        nogap: WakeMic.Nogap?,
        listener: Listener,
        verifier: WakeVerifier? = null,
        enforce: Boolean = true,
        livekit: LiveKitScorer? = null,
        speakerFactory: (() -> SpeakerVerifier?)? = null,
        speakerEnforce: Boolean = true,
    ): OpenWakeWordWake? {
      val app = context.applicationContext
      val assetsPresent = runCatching {
        for (a in listOf(MEL_ASSET, EMBED_ASSET, WAKE_ASSET)) app.assets.open(a).close()
        true
      }.getOrDefault(false)
      if (!assetsPresent) {
        Log.w(TAG, "openWakeWord assets missing under $ASSET_DIR/; using bundled detector")
        return null
      }
      return OpenWakeWordWake(app, threshold.coerceIn(0.01f, 0.99f), monitor, wakeWordLabel, nogap, listener, verifier, enforce, livekit, speakerFactory, speakerEnforce)
    }
  }
}
