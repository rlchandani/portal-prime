/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JarvisProbeSourceTest {
  @Test fun `each documented capture source is accepted`() {
    for (s in listOf("voice_recognition", "voice_communication", "voice_communication_incall"))
      assertEquals(s, RemoteCompanionJarvis.probeSource(JSONObject().put("source", s)))
  }

  @Test fun `the fleet action key rides along`() =
      assertEquals("voice_communication",
          RemoteCompanionJarvis.probeSource(JSONObject().put("action", "jarvis_probe").put("source", "voice_communication")))

  @Test fun `anything else is refused`() {
    assertNull(RemoteCompanionJarvis.probeSource(JSONObject().put("source", "mic")))
    assertNull(RemoteCompanionJarvis.probeSource(JSONObject().put("source", 3)))
    assertNull(RemoteCompanionJarvis.probeSource(JSONObject()))
    assertNull(RemoteCompanionJarvis.probeSource(JSONObject().put("source", "voice_recognition").put("x", 1)))
  }
}
