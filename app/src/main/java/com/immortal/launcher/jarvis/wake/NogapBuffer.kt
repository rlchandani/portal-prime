/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import com.immortal.launcher.jarvis.wake.monitor.MonitorRing

/**
 * The zero-gap handoff audio for one wake. While listening it keeps a rolling pre-roll of the most recent
 * [NogapPlan.PREROLL_MS] of raw PCM ([feedPreroll], a [MonitorRing], newest-last). On the wake [trigger] snapshots that
 * pre-roll as the start of the utterance; from then on [feedCommand] appends the warm-mic bridge audio (the command the
 * person is still speaking) until Jarvis's own mic is live, or until the [NogapPlan.capBytes] cap. [pcm] is the whole
 * buffer — pre-roll then command — ready to hand to Jarvis.
 *
 * Like [MonitorRing] and the capture loop it writes into one reused array on the audio thread rather than allocating
 * per frame, but all of the window, snapshot-ordering and cap logic is pure and JVM-tested ([NogapBufferTest]); the
 * AudioRecord and file glue over it is kept thin ([WakeMic], [com.immortal.launcher.NogapHandoff]).
 */
internal class NogapBuffer(
    prerollCapacityBytes: Int = NogapPlan.prerollCapacityBytes(),
    private val capBytes: Int = NogapPlan.capBytes(),
) {
  private val preroll = MonitorRing(prerollCapacityBytes)
  // The captured utterance once recording: pre-roll snapshot first, then the command, into a reused cap-sized array.
  private val recorded = ByteArray(capBytes.coerceAtLeast(0))
  private var recordedLen = 0
  private var recording = false
  // Where the command audio begins in [recorded]: the length of the pre-roll (wake-word) snapshot taken at [trigger].
  // Everything from here on is what the person said after the wake word — the region [speechPrefix] examines.
  private var commandStart = 0

  /** Buffer the most recent raw pre-AGC audio while still listening. No-op once [trigger] has started recording. */
  fun feedPreroll(src: ByteArray, length: Int) {
    if (recording) return
    preroll.append(src, length)
  }

  /**
   * The wake fired: start the utterance with the buffered pre-roll (newest [capBytes] if it is larger). The command
   * begins [commandBackBytes] before the trigger (0 = at it): the openWakeWord engine fires only after following the
   * stage-1 peak and the speaker check, by which time the person is already saying the command, so its start is
   * anchored back at the stage-1 crossing — otherwise the first word was never forwarded (owner, 2026-12-20).
   * Idempotent.
   */
  fun trigger(commandBackBytes: Int = 0) {
    if (recording) return
    recording = true
    val snapshot = preroll.snapshot()
    val take = minOf(snapshot.size, recorded.size)
    System.arraycopy(snapshot, snapshot.size - take, recorded, 0, take)
    recordedLen = take
    commandStart = (take - commandBackBytes.coerceAtLeast(0)).coerceAtLeast(0) and 1.inv() // whole samples
  }

  /** Append the first [length] bytes of command audio (whole samples), stopping at the cap. Only while recording. */
  fun feedCommand(src: ByteArray, length: Int) {
    if (!recording) return
    val room = recorded.size - recordedLen
    if (room <= 0) return
    val count = length.coerceIn(0, src.size) and 1.inv() // whole samples only
    val take = minOf(count, room - (room and 1)) // keep the appended run sample-aligned too
    if (take <= 0) return
    System.arraycopy(src, 0, recorded, recordedLen, take)
    recordedLen += take
  }

  /** True once the buffer has filled to the cap: the capture loop can stop bridging early. */
  fun full(): Boolean = recording && recordedLen >= recorded.size

  /** The whole handoff buffer — pre-roll then command — as a fresh array. Empty until [trigger]. */
  fun pcm(): ByteArray = recorded.copyOf(recordedLen)

  /** Where the command audio begins in the buffer (= the pre-roll length); exposed for tests. */
  fun commandStart(): Int = commandStart

  /**
   * The speech to forward to Jarvis: the command audio only, with its leading/trailing silence trimmed
   * ([NogapVad.commandWindow]). Empty when the command region holds no speech — a bare wake word with only silence or
   * room noise after it, which must NOT be forwarded (Gemini would transcribe the noise and answer it). Empty until
   * [trigger].
   */
  fun speechPrefix(): ByteArray {
    if (!recording) return ByteArray(0)
    val window = NogapVad.commandWindow(recorded, recordedLen, commandStart)
    if (window.isEmpty) return ByteArray(0)
    return recorded.copyOfRange(window.start, window.end)
  }
}
