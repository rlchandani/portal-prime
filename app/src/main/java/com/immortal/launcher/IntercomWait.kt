/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/** Why an intercom session ended by itself, as the page says it. */
internal enum class LanAudioEnd(val text: String) {
  NOBODY_LISTENED("Broadcast ended: nobody listened for 30 minutes. Start it again when you need it."),
  PEER_GONE("The other Portal stopped sending. Check it and try Listen again."),
}

/**
 * How long a broadcast may wait for someone to listen. A forgotten one would keep the microphone available and the
 * screen on all night. Every listener that joins starts the wait again when the last one leaves. Any thread.
 */
internal class IntercomWait(private val limitMs: Long = LIMIT_MS, private val now: () -> Long) {
  private var listeners = 0
  private var aloneSince = now()

  @Synchronized fun joined() { listeners++ }

  @Synchronized fun left() {
    if (listeners > 0) listeners--
    if (listeners == 0) aloneSince = now()
  }

  @get:Synchronized val over: Boolean get() = listeners == 0 && now() - aloneSince >= limitMs

  companion object {
    const val LIMIT_MS = 30 * 60_000L
  }
}

internal object IntercomSockets {
  /** The wait is looked at this often while no connection comes in. */
  const val ACCEPT_TICK_MS = 15_000
  /** A live broadcast sends many frames a second, silence included; this long without one means it is gone. */
  const val SILENT_PEER_MS = 15_000

  /** The next connection, or null once [wait] is over. Closing [server] throws, as a plain accept does. */
  @Throws(IOException::class)
  fun accept(server: ServerSocket, wait: IntercomWait, tickMs: Int = ACCEPT_TICK_MS): Socket? {
    server.soTimeout = tickMs
    while (!wait.over) {
      try { return server.accept() } catch (_: SocketTimeoutException) { /* look at the wait again */ }
    }
    return null
  }

  /** After the handshake: reading from a peer that vanished without closing fails instead of waiting for ever. */
  fun expectAudio(socket: Socket, silentMs: Int = SILENT_PEER_MS) { socket.soTimeout = silentMs }
}
