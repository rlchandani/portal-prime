/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A timer started from the phone, through the real route and store. */
class SharedTimerRouteTest {
  private val self = "11111111-1111-1111-1111-111111111111"
  private val otherRoom = "22222222-2222-2222-2222-222222222222"

  @After fun forget() {
    RemoteCompanionStore.forgetCachedId()
    forgetTimers()
  }

  /** The saved timers are read once per process. */
  private fun forgetTimers() =
      SharedTimers::class.java.getDeclaredField("loaded").apply { isAccessible = true }.setBoolean(null, false)

  @Test fun thePortalThatTookThePhonesTimerKeepsItsSoundInQuietHours() = AlarmTestDevice().use {
    forgetTimers()
    val known = RemoteCompanionStore::class.java.getDeclaredField("knownId").apply { isAccessible = true }.get(null) as OwnerMemo
    known.remember(context, self)

    val reply = SharedTimerRoute.handle(context, "POST",
        JSONObject().put("action", "start").put("durationMs", 600_000).put("name", "Pasta").put("from", "My phone"))

    assertEquals(200, reply.status)
    val shown = JSONObject(String(reply.jsonBytes!!, Charsets.UTF_8)).getJSONObject("timer")
    assertEquals("My phone", shown.getString("room"))
    val timer = SharedTimers.snapshot(context).single()
    fun soundsAtNight(portal: String) = SharedTimerRing.decide(quietHours = true, startedHere = timer.origin == portal).sound
    assertTrue(soundsAtNight(self))
    assertFalse("the other rooms stay silent", soundsAtNight(otherRoom))
    // What the other Portals get, older ones included: a Portal id, as for a timer started on a Portal.
    assertEquals(self, SharedTimerWire.encode(timer, timer.changedAtMs).getString("o"))
  }
}
