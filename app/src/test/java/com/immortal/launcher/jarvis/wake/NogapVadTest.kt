/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The command voice-activity decision: a bare wake word (silence/room noise after it) yields an empty window; a real
 * command is found, padded and has its trailing silence trimmed. Signals are built from the raw 16-bit LE PCM the
 * detector captures.
 */
class NogapVadTest {
  private val fb = NogapVad.FRAME_BYTES

  /** A 20 ms frame: a square wave of [amp] with [halfPeriod]-sample runs (so its zero-crossing rate is speech-like). */
  private fun speechFrame(amp: Int = 8_000, halfPeriod: Int = 8): ByteArray {
    val out = ByteArray(fb)
    for (i in 0 until NogapVad.FRAME_SAMPLES) {
      val s = if ((i / halfPeriod) % 2 == 0) amp else -amp
      out[2 * i] = (s and 0xFF).toByte()
      out[2 * i + 1] = (s shr 8).toByte()
    }
    return out
  }

  /** A 20 ms frame of all [value] samples (0 = digital silence; a non-zero value is a DC-biased, uncrossing frame). */
  private fun constFrame(value: Int = 0): ByteArray {
    val out = ByteArray(fb)
    for (i in 0 until NogapVad.FRAME_SAMPLES) {
      out[2 * i] = (value and 0xFF).toByte()
      out[2 * i + 1] = (value shr 8).toByte()
    }
    return out
  }

  /** A 20 ms frame that flips sign every sample: loud but all high-frequency (zero-crossing rate ~1.0). */
  private fun hissFrame(amp: Int = 8_000): ByteArray = speechFrame(amp, halfPeriod = 1)

  private fun concat(vararg frames: ByteArray): ByteArray {
    val out = ByteArray(frames.sumOf { it.size })
    var at = 0
    for (f in frames) { System.arraycopy(f, 0, out, at, f.size); at += f.size }
    return out
  }

  private fun frames(frame: () -> ByteArray, count: Int): Array<ByteArray> = Array(count) { frame() }

  @Test fun silenceAfterTheWakeWordIsEmpty() {
    val pcm = concat(*frames({ constFrame(0) }, 10))
    assertTrue(NogapVad.commandWindow(pcm, pcm.size, commandStart = 0).isEmpty)
  }

  @Test fun quietRoomNoiseBelowTheFloorIsEmpty() {
    // ~-50 dBFS: present but well under SPEECH_RMS_DBFS.
    val pcm = concat(*frames({ speechFrame(amp = 100) }, 10))
    assertTrue(NogapVad.commandWindow(pcm, pcm.size, commandStart = 0).isEmpty)
  }

  @Test fun aLoudDcFrameIsNotSpeech() {
    val pcm = concat(*frames({ constFrame(8_000) }, 10)) // loud but zero crossings
    assertTrue(NogapVad.commandWindow(pcm, pcm.size, commandStart = 0).isEmpty)
  }

  @Test fun loudHighFrequencyHissIsNotSpeech() {
    val pcm = concat(*frames({ hissFrame() }, 10))
    assertTrue(NogapVad.commandWindow(pcm, pcm.size, commandStart = 0).isEmpty)
  }

  @Test fun aSingleLoudFrameIsTooShortToBeSpeech() {
    val pcm = concat(constFrame(0), speechFrame(), constFrame(0), constFrame(0))
    assertTrue(NogapVad.commandWindow(pcm, pcm.size, commandStart = 0).isEmpty)
  }

  @Test fun aSpeechBurstIsFoundTrailingSilenceTrimmed() {
    // 2 silence, 5 speech, 10 silence. Lead pad clamps to 0; trail pad keeps 8 frames past the last voiced one.
    val pcm = concat(
        *frames({ constFrame(0) }, 2),
        *frames({ speechFrame() }, 5),
        *frames({ constFrame(0) }, 10),
    )
    val w = NogapVad.commandWindow(pcm, pcm.size, commandStart = 0)
    assertFalse(w.isEmpty)
    assertEquals(0, w.start) // first speech at frame 2; lead pad (8) clamps to 0
    assertEquals((2 + 5 + NogapVad.TRAIL_PAD_FRAMES) * fb, w.end) // last voiced end + 8-frame trail pad
  }

  @Test fun leadAndTrailPadsAreAppliedWhenThereIsRoom() {
    val lead = 12
    val speech = 5
    val trail = 12
    val pcm = concat(
        *frames({ constFrame(0) }, lead),
        *frames({ speechFrame() }, speech),
        *frames({ constFrame(0) }, trail),
    )
    val w = NogapVad.commandWindow(pcm, pcm.size, commandStart = 0)
    assertEquals((lead - NogapVad.LEAD_PAD_FRAMES) * fb, w.start)
    assertEquals((lead + speech + NogapVad.TRAIL_PAD_FRAMES) * fb, w.end)
  }

  @Test fun theWakeWordSegmentIsIgnored() {
    // Speech in the wake-word region [0, commandStart); only silence after it. Must read as no command.
    val wakeFrames = 4
    val pcm = concat(
        *frames({ speechFrame() }, wakeFrames),
        *frames({ constFrame(0) }, 6),
    )
    assertTrue(NogapVad.commandWindow(pcm, pcm.size, commandStart = wakeFrames * fb).isEmpty)
  }

  @Test fun commandSpeechIsFoundAfterTheWakeWord() {
    val wakeFrames = 4
    val pcm = concat(
        *frames({ speechFrame() }, wakeFrames), // wake word
        *frames({ speechFrame() }, 5), // the command
    )
    val w = NogapVad.commandWindow(pcm, pcm.size, commandStart = wakeFrames * fb)
    assertFalse(w.isEmpty)
  }
}
