package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsIntercomRoomsTest {
  private val now = 1_800_000_000_000L
  private fun peer(id: String, name: String, seen: Long = now, host: String? = "192.168.4.$id", fav: Boolean = false) =
      CallPeer(id = id, name = name, seenMs = seen, host = host, favourite = fav)

  @Test fun onlineRoomsComeFirstThenFavouritesThenByName() {
    val stale = now - CallTimings.OFFLINE_AFTER_MS - 1
    val rooms = ToolsIntercomRooms.rooms(listOf(
        peer("1", "Office", seen = stale), peer("2", "living Area"), peer("3", "Bedroom"), peer("4", "Kids", fav = true)), now)
    assertEquals(listOf("Kids", "Bedroom", "living Area", "Office"), rooms.map { it.name })
  }

  @Test fun listeningNeedsAnOnlineRoomWithAnAddress() {
    val online = ToolsIntercomRooms.rooms(listOf(peer("2", "Living")), now).single()
    assertTrue(online.canListen)
    assertEquals("Available · same Wi-Fi", ToolsIntercomRooms.statusLine(online))
    val noHost = ToolsIntercomRooms.rooms(listOf(peer("2", "Living", host = " ")), now).single()
    assertFalse(noHost.canListen)
    assertEquals("Online · address not shared yet", ToolsIntercomRooms.statusLine(noHost))
    val offline = ToolsIntercomRooms.rooms(listOf(peer("1", "Office", seen = 0)), now).single()
    assertFalse(offline.canListen)
    assertEquals("Offline", ToolsIntercomRooms.statusLine(offline))
  }
}
