/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android is asked about the battery until it answers, then never again. */
class BatteryPresenceTest {
  private var asked = 0
  private fun answer(value: Boolean?): () -> Boolean? = { asked++; value }

  @Test fun theFirstAnswerIsKept() {
    for (built in listOf(true, false)) {
      asked = 0
      val battery = BatteryPresence()
      repeat(3) { assertEquals(built, battery.present(answer(built))) }
      assertEquals(1, asked)
    }
  }

  @Test fun noAnswerIsAskedAgain() {
    val battery = BatteryPresence()
    assertFalse("early in the boot", battery.present(answer(null)))
    assertFalse(battery.present { throw IllegalStateException("system server gone") })
    assertTrue(battery.present(answer(true)))
  }
}
