/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class GuestNetworkSearchTest {
  @Test fun anEmptyListIsStillSearchingForFifteenSeconds() {
    assertEquals("Looking for networks…", GuestNetworkSearch.line(empty = true, waitedMs = 0))
    assertEquals("Looking for networks…", GuestNetworkSearch.line(empty = true, waitedMs = 14_999))
  }

  @Test fun thenItSaysThatNothingWasFoundAndWhatToDo() =
      assertEquals("No networks found. Try Refresh, or type the name.", GuestNetworkSearch.line(empty = true, waitedMs = 15_000))

  @Test fun networksThatTurnUpLateAreOffered() {
    for (waited in listOf(0L, 15_000L)) {
      assertEquals("Choose the network guests should join.", GuestNetworkSearch.line(empty = false, waitedMs = waited))
    }
  }
}
