/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/**
 * The pure plan behind the *zero-gap* wake handoff: the format of the raw PCM Hearthpane captures from just before the
 * wake-word trigger through the command that follows, the pre-roll window, and the hard cap on how much is buffered. No
 * I/O and no Android types, so every rule is JVM-tested ([NogapPlanTest]).
 *
 * On a wake Hearthpane keeps capturing the warm mic (the audio [WakeMic.bridge] used to discard) and hands it to Jarvis,
 * which feeds it into the Gemini Live stream ahead of its own live mic so "Jarvis <request>" reaches the model as one
 * unbroken utterance. The format is fixed to the detector's own input and to Jarvis's `PcmCaptureFormat`: raw 16 kHz
 * mono 16-bit little-endian PCM, no header.
 */
internal object NogapPlan {
  const val SAMPLE_RATE = 16_000
  const val CHANNELS = 1
  const val BITS_PER_SAMPLE = 16

  /**
   * How much audio *before* the trigger is kept, so the wake-word tail and the command's first phoneme are not clipped
   * by the detector's own decision latency. An on-device tuning knob (see docs/agents/nogap-handoff.md).
   */
  // 1 s: the openWakeWord engine anchors the command back at its stage-1 crossing, up to (peak follow 5 + 3) frames
  // × 80 ms = 640 ms before the fire, plus the original 300 ms of wake-word tail.
  const val PREROLL_MS = 1_000L

  /** The hard cap on the whole handoff buffer (pre-roll + command). Bounds memory and the file if Jarvis never starts. */
  const val CAP_MS = 4_000L

  /**
   * The warm-mic bridge window: how long a wake engine keeps the mic running after a fire, reading the command the
   * person is still speaking, before giving up and letting Jarvis's own mic take over. Both wake engines
   * ([WakeMic], [OpenWakeWordWake]) share this so the bridge duration never drifts between them. The bridge ends
   * earlier the moment Jarvis's card is really recording (see [com.immortal.launcher.jarvis.wake.JarvisRecording]).
   */
  const val BRIDGE_MS = 1_500L

  /** The bytes [ms] of 16 kHz mono 16-bit PCM occupies, always an even, sample-aligned count. */
  fun bytesForMs(ms: Long): Int {
    val clamped = ms.coerceAtLeast(0)
    val samples = SAMPLE_RATE.toLong() * clamped / 1000
    val bytes = samples * (BITS_PER_SAMPLE / 8) * CHANNELS
    return (bytes - (bytes and 1)).toInt() // drop a stray odd byte: keep samples whole
  }

  /** The whole-ms duration [bytes] of this PCM format occupies (for logging). Inverse of [bytesForMs]. */
  fun msForBytes(bytes: Int): Long {
    val bytesPerMs = SAMPLE_RATE.toLong() * (BITS_PER_SAMPLE / 8) * CHANNELS / 1000
    return if (bytesPerMs <= 0) 0 else bytes / bytesPerMs
  }

  /** The pre-roll ring's capacity in bytes. */
  /** The openWakeWord engine's capture frame: 80 ms of 16 kHz mono 16-bit. */
  const val OWW_FRAME_BYTES = 1_280 * 2

  /** Frames to anchor the command start before the fire beyond the stage-1 peak-follow frames. */
  const val COMMAND_ANCHOR_EXTRA_FRAMES = 3

  /**
   * How far before the openWakeWord fire the command starts, in bytes: the fire comes [peakFrames] frames after the
   * stage-1 crossing, plus the crossing frame, the fire frame and one frame for the end of "Jarvis". Pure.
   */
  fun commandBackBytes(peakFrames: Int): Int = (peakFrames.coerceAtLeast(0) + COMMAND_ANCHOR_EXTRA_FRAMES) * OWW_FRAME_BYTES

  fun prerollCapacityBytes(): Int = bytesForMs(PREROLL_MS)

  /** The hard cap in bytes on the whole handoff buffer. */
  fun capBytes(): Int = bytesForMs(CAP_MS)
}
