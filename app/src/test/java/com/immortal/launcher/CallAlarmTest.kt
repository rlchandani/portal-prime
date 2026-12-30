/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A call arriving while an alarm rings: the alarm can be stopped from the call page, and only by a tap there. */
class CallAlarmTest {
  private val device = AlarmTestDevice()
  private val kitchen = CallContact("22222222-2222-2222-2222-222222222222", "Kitchen")

  @After fun clear() = CallUnderWaking.resetForTest()

  private fun send(e: CallEvent) { CallNow.flow.value = CallMachine.reduce(CallNow.flow.value, e).state }
  private fun incoming() = send(CallEvent.Incoming("0123456789abcdef", kitchen, CallKind.CALL, true, "192.168.1.20", 8723,
      IncomingDecision.Ring(false), 1_000L))

  @Test fun ringingAnsweringAndHangingUpLeaveTheAlarmRinging() = device.use {
    val ring = AlarmRinging.started(0, "Work")
    incoming()
    assertEquals(ring, AlarmRinging.current())
    send(CallEvent.Accept(audioOnly = false, now = 2_000L))
    assertEquals(ring, AlarmRinging.current())
    send(CallEvent.HangUp(3_000L))
    assertEquals(ring, AlarmRinging.current())
  }

  @Test fun stopEndsTheAlarmAndNothingOpensOverTheCall() = device.use {
    AlarmRinging.started(0, "Work")
    incoming()
    CallAlarm.stop(context)
    assertNull(AlarmRinging.current())
    assertNull("not snoozed", snooze())
    assertNotNull("the call goes on", CallNow.call)
    assertTrue("$effects", effects.isEmpty())
  }

  @Test fun snoozeRingsAgainLaterAndTheCallGoesOn() = device.use {
    val ring = AlarmRinging.started(0, "Work")
    incoming()
    CallAlarm.snooze(context, ring)
    assertNull(AlarmRinging.current())
    assertEquals(elapsedMs + AlarmSnooze.MINUTES * 60_000L, snooze()!!.atMs)
    assertNotNull(CallNow.call)
    assertTrue("$effects", effects.isEmpty())
  }

  /** The page itself needs a Portal; this pins that every call screen has the strip above it. */
  @Test fun theStripIsAboveEveryCallScreen() {
    val app = File("src/main/java/com/immortal/launcher/CallScreens.kt").readText().substringAfter("fun CallApp(")
    assertTrue(app.indexOf("CallAlarmBar()") in 0 until app.indexOf("CallIncomingScreen("))
  }
}
