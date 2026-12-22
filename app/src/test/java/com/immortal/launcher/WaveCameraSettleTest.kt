/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.settings.SettingsSyncCatalog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The photo wave opens this room's camera, so no other room, and no update, may switch it on. */
class WaveCameraSettleTest {
  private fun ledger(on: Boolean, by: String) = SettingsSyncStore.encode(SyncLedger(records = mapOf(KEY to
      SyncRecord(KEY, on, SyncVersion(3, by), 1L)))).toString()

  @Test fun anotherPortalsValueIsNeverAccepted() {
    assertNull(SettingsSyncCatalog.household.wellFormed(KEY, true))
    assertTrue(KEY in SettingsSyncCatalog.NEVER_SYNC)
  }

  @Test fun onlyACameraAnotherRoomTurnedOnIsTurnedOff() {
    assertTrue(WaveCameraSettle.turnedOnElsewhere(ledger(true, KITCHEN), BEDROOM))
    assertFalse("this room chose it", WaveCameraSettle.turnedOnElsewhere(ledger(true, BEDROOM), BEDROOM))
    assertFalse(WaveCameraSettle.turnedOnElsewhere(ledger(false, KITCHEN), BEDROOM))
    assertFalse(WaveCameraSettle.turnedOnElsewhere("{}", BEDROOM))
    assertFalse(WaveCameraSettle.turnedOnElsewhere("not json", BEDROOM))
  }

  private companion object {
    const val KEY = "screensaver.gestureWave"
    const val KITCHEN = "11111111-1111-4111-8111-111111111111"
    const val BEDROOM = "22222222-2222-4222-8222-222222222222"
  }
}
