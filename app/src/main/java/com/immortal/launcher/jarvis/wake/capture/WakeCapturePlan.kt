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

  /** Each wake / near-miss take records this long after the countdown; enough for "Hey Jarvis" with headroom. */
  const val TAKE_CAPTURE_MS = 2_000L

  /** The room-sound take is a short continuous capture of ordinary life, used as background + long negatives. */
  const val ROOM_CAPTURE_MS = 60_000L

  /** Target take counts. "Jarvis" is the owner's preferred word, so it gets the larger share. */
  const val JARVIS_TAKES = 30
  const val HEY_JARVIS_TAKES = 20

  /** Hard cap on everything under the capture directory. Recording stops before a clip would cross it. */
  const val QUOTA_BYTES = 200L * 1024 * 1024

  /** Clips auto-delete once older than this, so forgotten recordings never linger on the Portal. */
  const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000

  /** Distance coaching cycled across the wake takes, so the model sees near and far-field voice. */
  private val DISTANCES = listOf("standing close", "across the room", "from the next doorway")

  /** Manner coaching cycled across the wake takes, so the model sees the owner's natural range. */
  private val MANNERS = listOf("normally", "quietly", "tired", "quickly", "slowly", "facing away")

  /** Near-miss words: hard negatives so the model learns what is *not* a wake (see plan §3.2 mode 2). */
  private val NEAR_MISS = listOf(
      "Travis", "Harvey", "service", "nervous", "jars", "Hey Siri", "Hey Alexa", "I told Jarvis to wait",
  )

  /**
   * The full ordered prompt sequence: the "Jarvis" takes, then the "Hey Jarvis" takes, then the near misses, and
   * finally one room-sound capture. Deterministic, so a test and the UI see the same list.
   */
  fun prompts(): List<WakeCapturePrompt> = buildList {
    addAll(wakeTakes(phrase = "Jarvis", count = JARVIS_TAKES, prefix = "jarvis"))
    addAll(wakeTakes(phrase = "Hey Jarvis", count = HEY_JARVIS_TAKES, prefix = "hey-jarvis"))
    NEAR_MISS.forEachIndexed { i, word ->
      add(WakeCapturePrompt(
          id = "near-miss-%02d".format(i + 1),
          kind = CaptureKind.NEGATIVE,
          phrase = word,
          coaching = "a sound-alike, not a wake — say it normally",
          captureMs = TAKE_CAPTURE_MS,
      ))
    }
    add(WakeCapturePrompt(
        id = "room-01",
        kind = CaptureKind.ROOM,
        phrase = "",
        coaching = "let the room be itself — this records whatever is heard, so ask others first",
        captureMs = ROOM_CAPTURE_MS,
    ))
  }

  private fun wakeTakes(phrase: String, count: Int, prefix: String): List<WakeCapturePrompt> =
      (0 until count).map { i ->
        val distance = DISTANCES[i % DISTANCES.size]
        val manner = MANNERS[(i / DISTANCES.size) % MANNERS.size]
        WakeCapturePrompt(
            id = "%s-%02d".format(prefix, i + 1),
            kind = CaptureKind.WAKE,
            phrase = phrase,
            coaching = "$distance, $manner",
            captureMs = TAKE_CAPTURE_MS,
        )
      }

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
