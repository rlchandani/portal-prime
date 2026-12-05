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

/** Pairing guesses only from the Portal's own page, another household Portal's page, or a native app. */
class RemotePairGateTest {
  @Test fun thePhonePageAndPortalToolkitMayPair() {
    assertTrue(RemotePairGate.allowed("application/json", "http://192.168.1.20:8723"))
    assertTrue(RemotePairGate.allowed("application/json; charset=utf-8", null))
  }

  @Test fun aWebPageElsewhereMayNot() {
    assertFalse(RemotePairGate.allowed("text/plain", null))
    assertFalse(RemotePairGate.allowed(null, null))
    assertFalse(RemotePairGate.allowed("application/json", "https://evil.example"))
  }
}
