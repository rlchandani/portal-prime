/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Intent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallScreenOffTest {
  @Test fun aLateMessageFromBeforeTheCallDoesNotEndIt() =
      assertFalse(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = true))

  @Test fun theScreenTurnedOffDuringACallEndsIt() = assertTrue(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = false))

  @Test fun afterAnIgnoredMessageTheNextRealOneStillCounts() {
    assertFalse(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = true))
    assertTrue(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = false))
  }

  @Test fun anUnknownScreenEndsTheCall() = assertTrue(CallScreenOff.ends(Intent.ACTION_SCREEN_OFF, interactive = null))

  @Test fun theScreenComingOnNeverEndsIt() {
    assertFalse(CallScreenOff.ends(Intent.ACTION_SCREEN_ON, interactive = true))
    assertFalse(CallScreenOff.ends(Intent.ACTION_SCREEN_ON, interactive = false))
    assertFalse(CallScreenOff.ends(null, interactive = false))
  }

  /**
   * The call page. Columns: the message came late (the screen is lit again) without an alarm, late with one, and promptly
   * (the screen is dark), which always ends it. E: the call ends, -: it goes on.
   */
  @Test fun whatAScreenOffMessageDoesToACall() {
    val table = """
      ringing   OPENING   -  -  E
      ringing   FRONT     -  E  E
      ringing   PAUSED    -  E  E
      ringing   STOPPED   E  E  E
      answered  OPENING   -  E  E
      answered  FRONT     -  E  E
      answered  PAUSED    -  E  E
      answered  STOPPED   E  E  E
    """.trimIndent().lines().map { it.split(Regex(" +")) }
    assertEquals(2 * CallScreenOff.Page.entries.size, table.size)
    for ((call, page, late, lateWithAlarm, prompt) in table) {
      fun ends(lit: Boolean?, alarm: Boolean) = if (CallScreenOff.endsCall(Intent.ACTION_SCREEN_OFF, lit, CallScreenOff.Page.valueOf(page),
              waking = alarm, answered = call == "answered")) "E" else "-"
      assertEquals("$call, $page, late", late, ends(lit = true, alarm = false))
      assertEquals("$call, $page, late under an alarm", lateWithAlarm, ends(lit = true, alarm = true))
      for (alarm in listOf(false, true)) {
        assertEquals("$call, $page, prompt, alarm $alarm", prompt, ends(lit = false, alarm = alarm))
        assertEquals("$call, $page, unknown screen, alarm $alarm", "E", ends(lit = null, alarm = alarm))
      }
    }
  }

  /** An alarm lights the screen: that is a screen-on message, or none. */
  @Test fun anAlarmAloneNeverHangsUp() {
    for (page in CallScreenOff.Page.entries) for (action in listOf(Intent.ACTION_SCREEN_ON, null)) for (answered in listOf(false, true))
      assertFalse("$page $action", CallScreenOff.endsCall(action, interactive = true, page, waking = true, answered))
  }

  @Test fun thePageIsPausedOnlyAfterItWasInFront() {
    fun page(stopped: Boolean, resumed: Boolean, before: Boolean) = CallScreenOff.Page.of(stopped, resumed, before)
    assertEquals(CallScreenOff.Page.OPENING, page(stopped = false, resumed = false, before = false))
    assertEquals(CallScreenOff.Page.FRONT, page(stopped = false, resumed = true, before = true))
    assertEquals(CallScreenOff.Page.PAUSED, page(stopped = false, resumed = false, before = true))
    assertEquals(CallScreenOff.Page.STOPPED, page(stopped = true, resumed = false, before = true))
  }

  /** The page needs a running Android: that it asks for these facts when the message arrives is read from the source. */
  @Test fun theCallPageAsksWhenTheMessageArrives() {
    val receive = receiveOf("CallActivity.kt")
    for (fact in listOf("PowerManager::class.java)?.isInteractive", "CallScreenOff.endsCall(intent.action",
        "Page.of(stopped, resumed, hasBeenInFront)", "waking = ScreenOwner.interrupting() != null", "phase?.beforeAnswer == false"))
      assertTrue(fact, fact in receive)
  }

  @Test fun theMessagePageAsksItToo() = asksTheScreen("CallMessageActivity.kt")

  private fun asksTheScreen(file: String) {
    val receive = receiveOf(file)
    assertTrue("PowerManager::class.java)?.isInteractive" in receive)
    assertTrue("CallScreenOff.ends(intent.action, interactive)" in receive)
  }

  private fun receiveOf(file: String): String {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }
    return File(root, file).readText().substringAfter("override fun onReceive(").substringBefore("\n  }\n")
  }
}
