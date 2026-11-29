/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

/**
 * The pure plan behind *Teach Jarvis your voice*: the ordered list of prompts the owner is guided through, the capture
 * format, and the storage quota / retention rules. No I/O and no Android types, so every rule is JVM-tested.
 *
 * The owner records their own real "Jarvis" / "Hey Jarvis" takes on the Portal so a personal wake model can be trained
 * on the in-room voice the synthetic-trained model misses (see docs/plans/jarvis-wake-training.md §3.2). Clips are kept
 * on the Portal only, never uploaded, and copied off over USB (see [WakeCaptureStore]).
 *
 * The capture format is fixed to the detector's own input so the training can reproduce the device pipeline: raw
 * 16 kHz mono 16-bit PCM, written *before* any pre-gain (WakeGain/WakeAgc) so the trainer applies its own gain.
 */
internal object WakeCapturePlan {
  const val SAMPLE_RATE = 16_000
  const val CHANNELS = 1
  const val BITS_PER_SAMPLE = 16

  /** Max length of a continuous wake take; the owner repeats the phrase, pausing between each, and taps Done when
   * they've said it enough. Off-device the long clip is auto-split by silence into individual ~2 s utterances. */
  const val WAKE_CAPTURE_MS = 60_000L

  /** Max length of the continuous near-miss take (sound-alikes). */
  const val NEAR_MISS_CAPTURE_MS = 30_000L

  /** The room-sound take is a short continuous capture of ordinary life, used as background + long negatives. */
  const val ROOM_CAPTURE_MS = 30_000L

  /** Hard cap on everything under the capture directory. Recording stops before a clip would cross it. */
  const val QUOTA_BYTES = 200L * 1024 * 1024

  /** Clips auto-delete once older than this, so forgotten recordings never linger on the Portal. */
  const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000

  /**
   * The continuous prompt sequence: two "keep saying it" wake takes (Hey Jarvis, then Jarvis), one sound-alike take,
   * and one room-sound take. Four recordings instead of fifty taps — the owner repeats the phrase at their own pace
   * and taps Done; the long clip is auto-split off-device. Deterministic, so a test and the UI see the same list.
   */
  fun prompts(): List<WakeCapturePrompt> = listOf(
      WakeCapturePrompt(
          id = "hey-jarvis",
          kind = CaptureKind.WAKE,
          phrase = "Hey Jarvis",
          coaching = "Say it, pause a beat, say it again — keep going, in your normal across-the-room voice. " +
              "Vary it a little (closer, further, quieter). Tap Done after about 15–20 times.",
          captureMs = WAKE_CAPTURE_MS,
      ),
      WakeCapturePrompt(
          id = "jarvis",
          kind = CaptureKind.WAKE,
          phrase = "Jarvis",
          coaching = "Same again with just “Jarvis” — repeat it with a short pause between each. Tap Done after " +
              "about 15–20 times.",
          captureMs = WAKE_CAPTURE_MS,
      ),
      WakeCapturePrompt(
          id = "near-miss",
          kind = CaptureKind.NEGATIVE,
          phrase = "Travis, Harvey, service, nervous, Hey Siri",
          coaching = "Say these sound-alikes a few times each so Jarvis learns what is NOT a wake. Tap Done when done.",
          captureMs = NEAR_MISS_CAPTURE_MS,
      ),
      WakeCapturePrompt(
          id = "room",
          kind = CaptureKind.ROOM,
          phrase = "",
          coaching = "Let the room be itself — talk normally, leave the TV on, whatever is usual. This records " +
              "whatever is heard, so ask others first. Tap Done when ready.",
          captureMs = ROOM_CAPTURE_MS,
      ),
  )

  /** The bytes one clip of [captureMs] occupies as 16 kHz mono 16-bit PCM plus a 44-byte WAV header. */
  fun clipBytes(captureMs: Long): Long {
    val samples = SAMPLE_RATE.toLong() * captureMs / 1000
    return WakeCaptureWriter.WAV_HEADER_BYTES + samples * (BITS_PER_SAMPLE / 8) * CHANNELS
  }

  /** True while [currentBytes] plus one more [nextClipBytes] clip stays within [QUOTA_BYTES]. */
  fun hasRoomFor(currentBytes: Long, nextClipBytes: Long): Boolean =
      currentBytes >= 0 && nextClipBytes >= 0 && currentBytes + nextClipBytes <= QUOTA_BYTES

  /** The clips older than [RETENTION_MS] at [nowMs]: the ones a retention sweep deletes. */
  fun expired(clips: List<StoredClip>, nowMs: Long): List<StoredClip> =
      clips.filter { nowMs - it.epochMs >= RETENTION_MS }
}

/** What a prompt asks the owner to do. */
internal enum class CaptureKind {
  /** A real wake phrase ("Jarvis" / "Hey Jarvis"): a positive training example. */
  WAKE,

  /** A near-miss word: a hard negative. */
  NEGATIVE,

  /** Continuous room sound: background + long negatives. */
  ROOM,
}

/**
 * One guided step: what to say ([phrase], empty for room sound), the [coaching] shown under it, how long the capture
 * window runs ([captureMs]), and a stable [id] that names the clip file and its sidecar.
 */
internal data class WakeCapturePrompt(
    val id: String,
    val kind: CaptureKind,
    val phrase: String,
    val coaching: String,
    val captureMs: Long,
)

/** A clip already on disk, as the quota / retention rules see it: just its name, size and recorded time. */
internal data class StoredClip(val name: String, val sizeBytes: Long, val epochMs: Long)
