/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import org.junit.Assert.assertEquals
import org.junit.Test

class WakePolicyLabelTest {
  @Test fun `listen decision reads listening`() =
      assertEquals("listening", WakePolicy.label(WakePolicy.Decision.Listen))

  @Test fun `pause decision names its reason`() =
      assertEquals("paused: the system screensaver is showing",
          WakePolicy.label(WakePolicy.Decision.Pause(WakePolicy.Reason.DREAMING)))

  @Test fun `no decision yet reads unknown`() = assertEquals("unknown", WakePolicy.label(null))
}
