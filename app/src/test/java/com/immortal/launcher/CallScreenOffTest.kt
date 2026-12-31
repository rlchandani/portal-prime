/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Intent
import java.io.File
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

  @Test fun theCallPageAsksTheScreenWhenTheMessageArrives() = asksTheScreen("CallActivity.kt")

  @Test fun underAnAlarmTheLitScreenDoesNotKeepTheCall() =
      assertTrue("isInteractive.takeIf { !stopped }" in receiveOf("CallActivity.kt"))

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
