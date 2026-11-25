/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The WAV header round trip and the sidecar manifest the training task reads. */
class WakeCaptureWriterTest {
  private fun le(header: ByteArray) = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)

  @Test fun theHeaderIsAValidSixteenKMonoPcmWav() {
    val pcmBytes = 64_000
    val header = WakeCaptureWriter.wavHeader(pcmBytes)
    assertEquals(WakeCaptureWriter.WAV_HEADER_BYTES, header.size)
    val buf = le(header)
    val riff = ByteArray(4).also { buf.get(it) }
    assertEquals("RIFF", String(riff, Charsets.US_ASCII))
    assertEquals(36 + pcmBytes, buf.int)             // chunk size
    val wave = ByteArray(4).also { buf.get(it) }
    assertEquals("WAVE", String(wave, Charsets.US_ASCII))
    val fmt = ByteArray(4).also { buf.get(it) }
    assertEquals("fmt ", String(fmt, Charsets.US_ASCII))
    assertEquals(16, buf.int)                         // fmt size
    assertEquals(1.toShort(), buf.short)              // PCM
    assertEquals(1.toShort(), buf.short)              // mono
    assertEquals(16_000, buf.int)                     // sample rate
    assertEquals(16_000 * 2, buf.int)                 // byte rate = rate * blockAlign
    assertEquals(2.toShort(), buf.short)              // block align = 2 bytes
    assertEquals(16.toShort(), buf.short)             // bits per sample
    val data = ByteArray(4).also { buf.get(it) }
    assertEquals("data", String(data, Charsets.US_ASCII))
    assertEquals(pcmBytes, buf.int)                   // data size matches pcm
  }

  @Test fun wavIsHeaderPlusSamplesUnchanged() {
    val pcm = ByteArray(8) { it.toByte() }
    val wav = WakeCaptureWriter.wav(pcm)
    assertEquals(WakeCaptureWriter.WAV_HEADER_BYTES + pcm.size, wav.size)
    val tail = wav.copyOfRange(WakeCaptureWriter.WAV_HEADER_BYTES, wav.size)
    assertTrue(pcm.contentEquals(tail))
  }

  @Test fun peakAndRmsReadLittleEndianSamples() {
    // Two samples: +100 and -200 (little-endian 16-bit).
    val pcm = byteArrayOf(100, 0, 0x38.toByte(), 0xFF.toByte()) // 100, -200
    assertEquals(200, WakeCaptureWriter.peak(pcm))
    val expectedRms = kotlin.math.sqrt((100.0 * 100 + 200.0 * 200) / 2)
    assertEquals(expectedRms, WakeCaptureWriter.rms(pcm), 1e-9)
  }

  @Test fun emptyPcmHasZeroLevels() {
    assertEquals(0, WakeCaptureWriter.peak(ByteArray(0)))
    assertEquals(0.0, WakeCaptureWriter.rms(ByteArray(0)), 0.0)
  }

  @Test fun theSidecarCarriesPromptTimestampAndDeviceFacts() {
    val entry = CaptureEntry(
        clipFile = "jarvis-01.wav",
        promptId = "jarvis-01",
        kind = CaptureKind.WAKE,
        phrase = "Jarvis",
        coaching = "across the room, quietly",
        timestampMs = 1_700_000_000_000L,
        portalSerial = "ABC123",
        portalModel = "Family",
        appVersion = "1.4.0",
        gainStage = "agc1",
        sampleRate = 16_000,
        rawRms = 1234.5,
        rawPeak = 9001,
    )
    val json = JSONObject(WakeCaptureWriter.sidecarJson(entry))
    assertEquals("jarvis-01.wav", json.getString("clip"))
    assertEquals("jarvis-01", json.getString("prompt_id"))
    assertEquals("wake", json.getString("kind"))
    assertEquals("Jarvis", json.getString("phrase"))
    assertEquals(1_700_000_000_000L, json.getLong("timestamp_ms"))
    assertEquals("ABC123", json.getString("portal_serial"))
    assertEquals("Family", json.getString("portal_model"))
    assertEquals("agc1", json.getString("gain_stage"))
    assertEquals(16_000, json.getInt("sample_rate"))
    assertEquals(9001, json.getInt("raw_peak"))
    assertEquals(1234.5, json.getDouble("raw_rms"), 1e-9)
  }
}
