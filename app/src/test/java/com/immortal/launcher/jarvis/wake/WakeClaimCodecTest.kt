/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tiny signed wake-claim body carried over the household bus. */
class WakeClaimCodecTest {
  @Test fun aClaimRoundTripsThroughTheWire() {
    val wire = WakeClaimCodec.encode(score = 0.73f, room = "Kitchen")
    val parsed = WakeClaimCodec.parse(wire)!!
    assertEquals(0.73f, parsed.score, 1e-4f)
    assertEquals("Kitchen", parsed.room)
  }

  @Test fun theBodyStaysTinyForTheDatagramLimit() {
    val wire = WakeClaimCodec.encode(0.9f, "A rather long room name that someone might pick")
    assertTrue("well under the 1400-char bus limit", wire.toString().length < 200)
  }

  @Test fun aScoreOutsideZeroToOneIsClampedWhenSentAndRejectedWhenForeign() {
    // Our own encode clamps, so it never emits an out-of-range score.
    assertEquals(1f, WakeClaimCodec.parse(WakeClaimCodec.encode(5f, ""))!!.score, 1e-4f)
    // A hand-rolled foreign body with a bad score is rejected outright.
    assertNull(WakeClaimCodec.parse(JSONObject().put("s", 2.0).put("r", "x")))
    assertNull(WakeClaimCodec.parse(JSONObject().put("s", -0.1).put("r", "x")))
  }

  @Test fun aBodyWithoutAScoreIsRejected() {
    assertNull(WakeClaimCodec.parse(JSONObject().put("r", "Den")))
    assertNull(WakeClaimCodec.parse(JSONObject().put("s", "not a number")))
  }

  @Test fun aMissingRoomParsesAsEmptyNotNull() {
    val parsed = WakeClaimCodec.parse(JSONObject().put("s", 0.5))!!
    assertEquals("", parsed.room)
  }
}
