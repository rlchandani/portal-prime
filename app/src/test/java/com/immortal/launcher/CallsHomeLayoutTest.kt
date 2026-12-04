package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** Design A3 (owner pick 2026-12-02): four faces, then three faces and a "+N more" tile. */
class CallsHomeLayoutTest {
  @Test fun upToFourRoomsAreAllFacesAndMoreBringTheOverflowTile() {
    assertEquals(CallsHomeLayout.Slots(1, 0), CallsHomeLayout.slots(1, 4))
    assertEquals(CallsHomeLayout.Slots(4, 0), CallsHomeLayout.slots(4, 4))
    assertEquals(CallsHomeLayout.Slots(3, 2), CallsHomeLayout.slots(5, 4))
    assertEquals(CallsHomeLayout.Slots(3, 5), CallsHomeLayout.slots(8, 4))
    assertEquals(CallsHomeLayout.Slots(0, 0), CallsHomeLayout.slots(0, 4))
  }

  @Test fun onlineCountsEveryoneButOfflineRooms() {
    val p = listOf(CallPresence.AVAILABLE, CallPresence.IN_CALL, CallPresence.QUIET, CallPresence.OFFLINE)
    assertEquals(3, CallsHomeLayout.onlineCount(p))
    assertEquals("Calls · 3 online", CallsHomeLayout.title(3, 4))
    assertEquals("Calls", CallsHomeLayout.title(0, 0))
  }
}
