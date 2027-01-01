/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import com.immortal.launcher.jarvis.wake.MicClaims

/**
 * Records one take for *Teach Jarvis your voice*. It mirrors `WakeMic.Session`: a single daemon capture thread at
 * audio priority reads 16 kHz mono int16 from `AudioSource.VOICE_RECOGNITION` — the exact source the detector uses —
 * but unlike the detector it keeps the samples **raw**, before any WakeAgc gain, so the training applies its own gain
 * (plan §3.2 / §1). No frontend, no model, no playback.
 *
 * It claims the mic through [MicClaims] for the whole capture, so the "Hey Jarvis" detector steps aside and never
 * competes for the input. One session records one clip of a fixed length, then releases the mic and reports the bytes
 * on the main thread; [cancel] stops it at once (a redo or leaving the screen).
 */
internal class WakeCaptureSession(private val events: Events) {
  interface Events {
    /** Main thread: a take finished with its raw little-endian int16 PCM (no header, no gain). */
    fun onCaptured(pcm: ByteArray)

    /** Main thread: the take could not be recorded; [reason] is for the log only. */
    fun onFailed(reason: String)
  }

  private val main = Handler(Looper.getMainLooper())

  @Volatile private var live = false
  @Volatile private var finishing = false
  @Volatile private var record: AudioRecord? = null
  private var thread: Thread? = null

  val active: Boolean get() = live

  /** Main thread. Records up to [captureMs] of raw audio unless a capture is already running. The capture can be
   * ended early and KEPT with [finish] (continuous "keep saying it" takes), or discarded with [cancel]. */
  fun start(captureMs: Long) {
    if (live) return
    finishing = false
    live = true
    val targetBytes = (WakeCapturePlan.SAMPLE_RATE.toLong() * captureMs / 1000 * 2).toInt()
    thread = Thread({ run(targetBytes) }, "wake-capture").apply { isDaemon = true; start() }
  }

  /** Main thread. Ends the current capture early but DELIVERS what was collected via [Events.onCaptured] — the owner
   * tapped "Done" on a continuous take. No-op if nothing is recording. */
  fun finish() {
    if (live) finishing = true
  }

  /** Main thread. Stops the current capture at once; no [Events] callback follows a cancel. */
  fun cancel() {
    live = false
    finishing = false
    record?.let { rec -> stopper.execute { runCatching { rec.stop() } } }
  }

  private fun run(targetBytes: Int) {
    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
    // Hold the mic for the whole take so the wake detector pauses (MicClaims fires its onChange).
    MicClaims.claim().use {
      val rec = open() ?: return fail("mic unavailable")
      record = rec
      try {
        val pcm = capture(rec, targetBytes) ?: return
        post { events.onCaptured(pcm) }
      } catch (e: RuntimeException) {
        Log.w(TAG, "capture failed: ${e.javaClass.simpleName}")
        fail("capture error")
      } finally {
        record = null
        runCatching { rec.stop() }
        rec.release()
      }
    }
  }

  /** Reads until [targetBytes] are collected or the session is cancelled. Null means cancelled (no callback). */
  private fun capture(rec: AudioRecord, targetBytes: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream(targetBytes)
    val buffer = ByteArray(READ_BYTES)
    if (!live) return null // cancelled while the microphone was being prepared: it never opens
    rec.startRecording()
    if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
      fail("mic busy")
      return null
    }
    while (live && !finishing && out.size() < targetBytes) {
      val n = rec.read(buffer, 0, READ_BYTES)
      if (n < 0) {
        fail("read error $n")
        return null
      }
      val take = minOf(n, targetBytes - out.size())
      out.write(buffer, 0, take)
    }
    if (!live) return null // cancelled — discard
    return out.toByteArray() // reached target or finished early (Done) — keep
  }

  private fun fail(reason: String) = post { events.onFailed(reason) }

  private fun post(block: () -> Unit) {
    live = false
    main.post(block)
  }

  @SuppressLint("MissingPermission") // The screen is only reachable with RECORD_AUDIO granted (WakePolicy).
  private fun open(): AudioRecord? {
    val min = AudioRecord.getMinBufferSize(WakeCapturePlan.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT)
    val rec = runCatching {
      AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, WakeCapturePlan.SAMPLE_RATE,
          AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, BUFFER_BYTES))
    }.getOrNull() ?: return null
    if (rec.state == AudioRecord.STATE_INITIALIZED) return rec
    rec.release()
    return null
  }

  private companion object {
    const val TAG = "WakeCapture"
    const val READ_BYTES = 3_200 // 100 ms of 16 kHz mono int16
    const val BUFFER_BYTES = 8 * READ_BYTES

    /** One daemon thread for recorder stops, off the main thread (as WakeMic does). */
    val stopper: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
      Thread(task, "wake-capture-stop").apply { isDaemon = true }
    }
  }
}
