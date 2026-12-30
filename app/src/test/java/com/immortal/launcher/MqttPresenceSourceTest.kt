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
    assertEquals("seen in the dark", "portal", mqttPresenceSource(state(Presence.UNKNOWN, PresenceSource.PROXY), cameraSees = true))
    assertEquals("the screen was switched off", "portal", mqttPresenceSource(state(Presence.ABSENT, PresenceSource.PROXY), cameraSees = true))
    assertEquals("nobody seen", "proxy", mqttPresenceSource(state(Presence.ABSENT, PresenceSource.PROXY)))
    assertEquals("a touch", "proxy", mqttPresenceSource(state(Presence.PRESENT, PresenceSource.PROXY), cameraSees = true))
  }

  /** The detector's thread keeps the screen it read; the main thread keeps the presence it read. */
  @Test fun twoThreadsNeverOverwriteEachOthersHalf() {
    val current = PresenceHub::class.java.getDeclaredField("current").apply { isAccessible = true }
    val before = PresenceHub.current
    val context = Mockito.mock(Context::class.java)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
    try {
      repeat(5_000) { round ->
        current.set(PresenceHub, PresenceState(Presence.ABSENT, ScreenState.DREAMING, confident = true, sinceMs = 0L))
        val start = java.util.concurrent.CyclicBarrier(2)
        // android.util.Log is not available on these threads; it throws after the state is written.
        listOf<() -> Unit>({ PresenceHub.onAppFocused(context) }, { PresenceHub.onMetaPresence(context, true) })
            .map { event -> pool.submit { start.await(); runCatching(event) } }.forEach { it.get() }
        assertEquals("round $round", Presence.PRESENT to ScreenState.INTERACTIVE,
            PresenceHub.current.presence to PresenceHub.current.screen)
      }
    } finally {
      pool.shutdownNow()
      current.set(PresenceHub, before)
    }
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
