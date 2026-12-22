/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito

class MqttPresenceSourceTest {
  private fun state(p: Presence, source: PresenceSource) =
      PresenceState(p, ScreenState.INTERACTIVE, confident = true, sinceMs = 5L, source = source)

  /** The attribute said "proxy" for verdicts that really came from Meta's camera detector. */
  @Test fun theCameraDetectorIsNamedAsTheSource() {
    assertEquals("portal", mqttPresenceSource(state(Presence.PRESENT, PresenceSource.PORTAL)))
    assertEquals("portal", mqttPresenceSource(state(Presence.ABSENT, PresenceSource.PORTAL)))
    assertEquals("proxy", mqttPresenceSource(state(Presence.PRESENT, PresenceSource.PROXY)))
    assertEquals("screen", mqttPresenceSource(state(Presence.UNKNOWN, PresenceSource.PORTAL)))
  }

  @Test fun aNewSourceForTheSameAnswerIsRecordedWithoutWakingListeners() {
    val current = PresenceHub::class.java.getDeclaredField("current").apply { isAccessible = true }
    val before = PresenceHub.current
    var calls = 0
    val listener = PresenceHub.Listener { calls++ }
    Mockito.mockStatic(Log::class.java).use {
      try {
        current.set(PresenceHub, state(Presence.PRESENT, PresenceSource.PROXY))
        PresenceHub.addListener(listener) // replays once
        PresenceHub.onMetaPresence(Mockito.mock(Context::class.java), present = true)
        assertEquals(state(Presence.PRESENT, PresenceSource.PORTAL), PresenceHub.current)
        assertEquals(1, calls)
      } finally {
        PresenceHub.removeListener(listener)
        current.set(PresenceHub, before)
      }
    }
  }
}
