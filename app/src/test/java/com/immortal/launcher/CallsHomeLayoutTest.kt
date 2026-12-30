package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Design A3 (owner pick 2026-12-02): four faces, then three faces and a "+N more" tile. */
class CallsHomeLayoutTest {
  @Test fun theSmartLineKeepsTheDayAndDropsNewMessageFirst() {
    fun form(room: Int, full: Int = 300, time: Int = 180): CallsHomeLayout.LineForm = CallsHomeLayout.lineForm(room, gap = 12, full = full, time = time)
    assertEquals(CallsHomeLayout.LineForm(stacked = false, timeOnly = false), form(612))
    assertEquals(CallsHomeLayout.LineForm(stacked = false, timeOnly = true), form(610))
    assertEquals(CallsHomeLayout.LineForm(stacked = false, timeOnly = true), form(372))
    assertEquals(CallsHomeLayout.LineForm(stacked = true, timeOnly = false), form(370))
    assertEquals(CallsHomeLayout.LineForm(stacked = true, timeOnly = true), form(299))
    assertEquals("A missed call has no words to drop", CallsHomeLayout.LineForm(stacked = true, timeOnly = false), form(200, full = 180))
  }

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

  // Home UX #2 (mock h2-after): the standard 1x1 card's content area is ~396 x 286 dp.
  @Test fun twoRoomsAtTheStandardSlotGetTheApprovedSizes() {
    val m = CallsHomeLayout.faceMetrics(1f, 396f, 286f, columns = 2, hasLine = false)
    assertEquals(136f, m.avatar, 0.01f)
    assertEquals(30f, m.name, 0.01f)
    assertEquals(22f, m.status, 0.01f)
    assertEquals(190f, m.column, 0.01f)
  }

  @Test fun facesScaleWithALargerSlot() {
    val m = CallsHomeLayout.faceMetrics(1.4f, 900f, 520f, columns = 2, hasLine = false)
    assertEquals(136f * 1.4f, m.avatar, 0.01f)
    assertEquals(30f * 1.4f, m.name, 0.01f)
    assertEquals(190f * 1.4f, m.column, 0.01f)
  }

  @Test fun fourRoomsFitTheirColumnsAndTheirTypeFollowsWithinAFloor() {
    val m = CallsHomeLayout.faceMetrics(1f, 396f, 286f, columns = 4, hasLine = false)
    assertEquals(99f * 0.8f, m.avatar, 0.01f)
    // The tile shrank to 58% of its size; the names stop at 70%.
    assertEquals(21f, m.name, 0.01f)
    assertTrue(m.avatar <= m.column)
  }

  @Test fun theSmartLineLeavesLessHeightAndTheTilesFitUnderIt() {
    val alone = CallsHomeLayout.faceMetrics(1f, 396f, 286f, columns = 2, hasLine = false)
    val withLine = CallsHomeLayout.faceMetrics(1f, 396f, 200f, columns = 2, hasLine = true)
    assertTrue(withLine.avatar < alone.avatar)
    val labels = (withLine.name + withLine.status) * CallsHomeLayout.LINE + withLine.gap + withLine.pad * 2
    assertTrue(withLine.avatar + labels <= 200.01f)
  }

  @Test fun anUnmeasuredOrTinyAreaStillDrawsAFace() {
    assertEquals(136f, CallsHomeLayout.faceMetrics(1f, 396f, Float.POSITIVE_INFINITY, 2, false).avatar, 0.01f)
    assertEquals(40f, CallsHomeLayout.faceMetrics(0.7f, 60f, 40f, 4, false).avatar, 0.01f)
  }
}
