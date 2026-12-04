/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The Intercom "Listen to another Portal" list (owner-approved 2026-12-04): the household's
 * Portals heard on the bus, instead of a typed address. Pure and unit-tested.
 */
internal object ToolsIntercomRooms {
    data class Room(val id: String, val name: String, val address: String?, val presence: CallPresence) {
        /** Listening needs the room online and an address from its signed hello. */
        val canListen: Boolean get() = address != null && presence != CallPresence.OFFLINE
    }

    /** Online rooms first, then favourites, then by name, so the one you can use sits on top. */
    fun rooms(peers: List<CallPeer>, nowMs: Long): List<Room> =
        peers.map { Room(it.id, it.name, it.host?.takeIf(String::isNotBlank), CallPolicy.presence(it, nowMs)) to it.favourite }
            .sortedWith(compareBy<Pair<Room, Boolean>> { it.first.presence == CallPresence.OFFLINE }
                .thenByDescending { it.second }.thenBy { it.first.name.lowercase() })
            .map { it.first }

    fun statusLine(room: Room): String = when {
        room.presence == CallPresence.OFFLINE -> "Offline"
        room.address == null -> "Online · address not shared yet"
        room.presence == CallPresence.IN_CALL -> "In a call · same Wi-Fi"
        room.presence == CallPresence.QUIET -> "Quiet hours · same Wi-Fi"
        else -> "Available · same Wi-Fi"
    }
}
