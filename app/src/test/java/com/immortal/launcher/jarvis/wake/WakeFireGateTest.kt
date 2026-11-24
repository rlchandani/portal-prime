/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The orthogonal false-fire gate. Thresholds come from Family's live logs: real wakes at gain ≈1.0–1.4 on loud,
 * close speech (pre-AGC RMS ≈ -20…-30 dBFS); false fires clustered at gain ≈7–32 on quiet ambient (RMS ≈ -40…-85).
 * A fire is allowed when the AGC barely amplified (loud/close) OR the raw input was genuinely loud; it is rejected
 * only when the model scored high purely because quiet ambient was amplified up.
 */
class WakeFireGateTest {
  private fun decide(rms: Double?, gain: Float, score: Float = 0.9f) =
      WakeFireGate.decide(rms, gain, score)

  @Test fun loudCloseRealWakeFires() {
    // Owner's real wake: gain ~1, high energy. Must ALWAYS pass (zero regression).
    assertEquals(WakeFireGate.Decision.Fire, decide(rms = -25.0, gain = 1.2f))
  }

  @Test fun quietAmbientAmplifiedUpIsRejected() {
    // Classic false fire: near-silent input amplified ×24, model scored high anyway.
    val decision = decide(rms = -60.0, gain = 24f)
    assertTrue(decision is WakeFireGate.Decision.Reject)
  }

  @Test fun rejectionReasonCarriesTheNumbers() {
    val decision = decide(rms = -72.3, gain = 18f, score = 0.84f) as WakeFireGate.Decision.Reject
    assertTrue(decision.reason, decision.reason.contains("gain=18"))
    assertTrue(decision.reason, decision.reason.contains("-72.3"))
    assertTrue(decision.reason, decision.reason.contains("0.84"))
  }

  @Test fun loudInputFiresEvenAtHighGain() {
    // Energy floor alone is enough: a genuinely loud speaker fires regardless of what the AGC gain happened to be.
    assertEquals(WakeFireGate.Decision.Fire, decide(rms = -20.0, gain = 30f))
  }

  @Test fun gentleGainFiresEvenOnQuietMeasuredEnergy() {
    // Gain cap alone is enough: the AGC barely amplified, so the speaker was loud/close even if the windowed RMS
    // reading is modest. Either signal saying "real speaker" fires.
    assertEquals(WakeFireGate.Decision.Fire, decide(rms = -50.0, gain = 1.0f))
  }

  @Test fun gainExactlyAtCapFires() {
    assertEquals(WakeFireGate.Decision.Fire, decide(rms = -60.0, gain = WakeFireGate.MAX_FIRE_GAIN))
  }

  @Test fun gainJustAboveCapWithQuietInputIsRejected() {
    val justAbove = WakeFireGate.MAX_FIRE_GAIN + 0.1f
    assertTrue(decide(rms = -60.0, gain = justAbove) is WakeFireGate.Decision.Reject)
  }

  @Test fun rmsExactlyAtFloorFires() {
    assertEquals(WakeFireGate.Decision.Fire, decide(rms = WakeFireGate.MIN_FIRE_RMS_DBFS, gain = 20f))
  }

  @Test fun rmsJustBelowFloorAtHighGainIsRejected() {
    val justBelow = WakeFireGate.MIN_FIRE_RMS_DBFS - 0.1
    assertTrue(decide(rms = justBelow, gain = 20f) is WakeFireGate.Decision.Reject)
  }

  @Test fun digitalSilenceAtHighGainIsRejected() {
    // A silenced client reads pure zero; null RMS can never be a real wake.
    assertTrue(decide(rms = null, gain = 32f) is WakeFireGate.Decision.Reject)
  }

  @Test fun digitalSilenceAtUnityGainStillFires() {
    // Defensive: if the gain says loud/close, honour it even when the window had no energy to measure.
    assertEquals(WakeFireGate.Decision.Fire, decide(rms = null, gain = 1.0f))
  }
}
