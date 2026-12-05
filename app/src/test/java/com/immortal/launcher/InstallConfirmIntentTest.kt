/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The installer's confirm screen may open; anything aimed back into Hearthpane may not. */
class InstallConfirmIntentTest {
  private val own = "com.immortal.launcher"

  @Test fun theSystemInstallerConfirmOpens() {
    assertTrue(InstallConfirmIntent.safe("com.google.android.packageinstaller", null, own))
    assertTrue(InstallConfirmIntent.safe(null, null, own))
  }

  @Test fun anIntentAimedAtOurOwnScreensIsRefused() {
    assertFalse(InstallConfirmIntent.safe(own, null, own))
    assertFalse(InstallConfirmIntent.safe(null, own, own))
  }
}
