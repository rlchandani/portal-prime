/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns a raw PCM take into the bytes that land on disk: a canonical 44-byte WAV header + the samples, and a sidecar
 * JSON describing the take. Pure (bytes in, bytes out), so the header layout and the manifest shape are JVM-tested and
 * the training task can rely on them. No gain, no resampling: the samples are written exactly as the mic delivered
 * them, before any WakeGain/WakeAgc, so the trainer applies its own gain.
 */
internal object WakeCaptureWriter {
  const val WAV_HEADER_BYTES = 44

  /** The canonical WAV/PCM header for [pcmBytes] of 16 kHz mono 16-bit audio. Always [WAV_HEADER_BYTES] long. */
  fun wavHeader(
      pcmBytes: Int,
      sampleRate: Int = WakeCapturePlan.SAMPLE_RATE,
      channels: Int = WakeCapturePlan.CHANNELS,
      bitsPerSample: Int = WakeCapturePlan.BITS_PER_SAMPLE,
  ): ByteArray {
    val byteRate = sampleRate * channels * (bitsPerSample / 8)
    val blockAlign = channels * (bitsPerSample / 8)
    return ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
      putAscii("RIFF")
      putInt(36 + pcmBytes)            // chunk size: everything after this field
      putAscii("WAVE")
      putAscii("fmt ")
      putInt(16)                       // fmt subchunk size (PCM)
      putShort(1)                      // audio format: 1 = PCM
      putShort(channels.toShort())
      putInt(sampleRate)
      putInt(byteRate)
      putShort(blockAlign.toShort())
      putShort(bitsPerSample.toShort())
      putAscii("data")
      putInt(pcmBytes)
    }.array()
  }

  /** A complete WAV file: the header for [pcm]'s length followed by the samples unchanged. */
  fun wav(pcm: ByteArray): ByteArray = wavHeader(pcm.size) + pcm

  /** The sidecar JSON for one take, written next to its `.wav` so the training task knows what each clip is. */
  fun sidecarJson(entry: CaptureEntry): String = JSONObject().apply {
    put("clip", entry.clipFile)
    put("prompt_id", entry.promptId)
    put("kind", entry.kind.name.lowercase())
    put("phrase", entry.phrase)
    put("coaching", entry.coaching)
    put("timestamp_ms", entry.timestampMs)
    put("portal_serial", entry.portalSerial)
    put("portal_model", entry.portalModel)
    put("app_version", entry.appVersion)
    put("gain_stage", entry.gainStage)
    put("sample_rate", entry.sampleRate)
    put("raw_rms", entry.rawRms)
    put("raw_peak", entry.rawPeak)
  }.toString(2)

  /** The peak absolute sample in [len] bytes of little-endian 16-bit PCM (0..32768). */
  fun peak(pcm: ByteArray, len: Int = pcm.size): Int {
    var max = 0
    var i = 0
    while (i + 1 < len) {
      val sample = kotlin.math.abs((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8))
      if (sample > max) max = sample
      i += 2
    }
    return max
  }

  /** The RMS of [len] bytes of little-endian 16-bit PCM (0.0..32768.0). */
  fun rms(pcm: ByteArray, len: Int = pcm.size): Double {
    var sum = 0.0
    var count = 0
    var i = 0
    while (i + 1 < len) {
      val sample = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
      sum += sample.toDouble() * sample
      count++
      i += 2
    }
    return if (count == 0) 0.0 else kotlin.math.sqrt(sum / count)
  }

  private fun ByteBuffer.putAscii(s: String): ByteBuffer = put(s.toByteArray(Charsets.US_ASCII))
}

/**
 * The facts recorded alongside one take. [portalSerial]/[portalModel] say which Portal it came from, [gainStage] which
 * pre-gain the detector runs so the trainer can match it, and [rawRms]/[rawPeak] the un-gained levels for a quick
 * quality glance. Nothing here identifies a person beyond the device the owner chose to record on.
 */
internal data class CaptureEntry(
    val clipFile: String,
    val promptId: String,
    val kind: CaptureKind,
    val phrase: String,
    val coaching: String,
    val timestampMs: Long,
    val portalSerial: String,
    val portalModel: String,
    val appVersion: String,
    val gainStage: String,
    val sampleRate: Int,
    val rawRms: Double,
    val rawPeak: Int,
)
