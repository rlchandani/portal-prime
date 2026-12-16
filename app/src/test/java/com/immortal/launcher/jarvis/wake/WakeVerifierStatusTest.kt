/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.json.JSONObject

class WakeVerifierStatusTest {
  @Test fun `livekit portal reports the speaker check as the active gate, not the stale stage-2 file`() {
    val s = WakeVerifierStatus.json(mode = "enforce", livekit = true, stage2Threshold = 0.9096, speakerThreshold = 2.787,
        speakerPeople = 1)
    assertEquals("speaker", s.getString("gate"))
    assertEquals(2.787, s.getDouble("threshold"), 1e-9)
    assertEquals(1, s.getJSONObject("speaker").getInt("people"))
    assertTrue(s.getJSONObject("stage2").getBoolean("staged"))
    assertFalse(s.getJSONObject("stage2").getBoolean("active"))
  }

  @Test fun `oww portal reports the stage-2 verifier as the active gate`() {
    val s = WakeVerifierStatus.json(mode = "shadow", livekit = false, stage2Threshold = 0.9096, speakerThreshold = 2.787,
        speakerPeople = 1)
    assertEquals("stage2", s.getString("gate"))
    assertEquals(0.9096, s.getDouble("threshold"), 1e-9)
    assertTrue(s.getJSONObject("stage2").getBoolean("active"))
    assertTrue(s.getBoolean("staged"))
  }

  @Test fun `livekit with no enrollment has no gate and says so`() {
    val s = WakeVerifierStatus.json(mode = "enforce", livekit = true, stage2Threshold = 0.9096, speakerThreshold = null,
        speakerPeople = 0)
    assertEquals("none", s.getString("gate"))
    assertEquals(JSONObject.NULL, s.get("threshold"))
    assertFalse(s.getBoolean("staged"))
    assertFalse(s.getJSONObject("speaker").getBoolean("staged"))
  }

  @Test fun `mode off disables whichever gate is staged`() {
    val s = WakeVerifierStatus.json(mode = "off", livekit = true, stage2Threshold = null, speakerThreshold = 2.787,
        speakerPeople = 2)
    assertEquals("none", s.getString("gate"))
    assertEquals("off", s.getString("mode"))
    assertTrue(s.getJSONObject("speaker").getBoolean("staged"))
  }
}
