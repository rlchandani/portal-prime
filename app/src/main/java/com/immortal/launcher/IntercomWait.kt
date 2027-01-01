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
  /** The others: this Portal was listening, and is not any more. */
  ROOM_ENDED("The other room ended its broadcast. You are no longer listening."),
  GAVE_UP("Couldn't reconnect for an hour. You are no longer listening."),
  ROOM_CLOSED("The connection was lost and the other room has closed its microphone. You are no longer listening."),
  LIMIT_REACHED("2 hours are over and you are no longer listening. Tap Listen again if you still need it."),
  NEW_BROADCAST("The connection was lost and the other room has started a new broadcast. You are not listening to it."),
}

/**
 * How long a broadcast may wait for someone to listen. A forgotten one would keep the microphone available and the
 * screen on all night. A listener that vanished without saying goodbye is most likely reconnecting, so the wait holds
 * for it, up to [lostHoldMs]: as long as a listener goes on trying ([IntercomListening]). Any thread.
 */
internal class IntercomWait(
    private val limitMs: Long = LIMIT_MS,
    private val lostHoldMs: Long = LOST_HOLD_MS,
    /** A room that was asked and allowed it: nobody in it watches the broadcast, so the listener must show it is there. */
    private val asked: Boolean = false,
    private val now: () -> Long,
) {
  /** In an asked room a lost connection counts as long as a missing sign, also from an older version: it tries again sooner. */
  private val holdMs = if (asked) SILENT_MS else lostHoldMs
  /** Somebody stopped and nobody is connected: only one that gives signs, and so is surely trying, is still waited for. */
  private var leftAlone = false

  /** One connection of the Portal [peer]; [no] counts up. */
  class Visit internal constructor(val peer: String, internal val no: Int)

  private val here = HashSet<Visit>()
  private val lost = HashMap<String, Long>()
  private var aloneSince = now()
  private val began = aloneSince
  private var visits = 0
  /** The newest visit of a Portal when its person stopped listening: an older connection that ends later says nothing. */
  private val goodbyes = HashMap<String, Int>()
  /** The last sign of life of each listener that gives one. An older version gives none: its connection has to do. */
  private val signs = HashMap<String, Long>()

  @Synchronized fun sign(peer: String) { signs[peer] = now() }

  /**
   * Who is listening, or has lost the connection and may still come back. The microphone of an asked room closes when the
   * last of them is gone, or at once when the one that was allowed taps Stop ([IntercomAsk]).
   */
  @get:Synchronized val listeners: Set<String> get() = listeners(now())

  private fun listeners(at: Long): Set<String> =
      (here.map { it.peer } + lost.filter { (peer, since) -> at - since < holdMs && (!leftAlone || peer in signs) }.keys)
          .filterNot { silent(it, at) }.toSortedSet()

  private fun silent(peer: String, at: Long): Boolean = signs[peer]?.let { at - it >= SILENT_MS } == true

  /** Listeners of an asked room whose connection still stands although they gave no sign for too long; they count no more. */
  @Synchronized fun dropSilent(): Set<String> {
    if (!asked) return emptySet()
    val at = now()
    val gone = here.map { it.peer }.filter { silent(it, at) }.toSet()
    here.removeAll { it.peer in gone }
    return gone
  }

  @Synchronized fun joined(peer: String): Visit {
    lost.remove(peer)
    leftAlone = false
    if (peer in signs) signs[peer] = now() // it has just shown that it is there
    return Visit(peer, ++visits).also(here::add)
  }

  /** [goodbye]: its person stopped listening. Otherwise the connection broke. */
  @Synchronized fun left(visit: Visit, goodbye: Boolean) {
    if (!here.remove(visit)) return
    if (goodbye) { lost.remove(visit.peer); signs.remove(visit.peer); goodbyes[visit.peer] = visits }
    else if (here.none { it.peer == visit.peer } && visit.no > (goodbyes[visit.peer] ?: 0)) lost[visit.peer] = now()
    if (here.isEmpty()) { aloneSince = now(); leftAlone = asked && goodbye }
  }

  @get:Synchronized val over: Boolean
    get() {
      val at = now()
      if (asked && (if (visits == 0) at - began >= FIRST_MS else listeners(at).isEmpty())) return true
      return here.isEmpty() && at - aloneSince >= limitMs && lost.values.none { at - it < holdMs }
    }


  companion object {
    /** The Portal that asked connects within seconds, or it has left meanwhile. */
    const val FIRST_MS = 60_000L
    /** Without a sign of life for this long a listener is gone. Bad Wi-Fi for a minute must not end a baby monitor. */
    const val SILENT_MS = 75_000L
    const val LIMIT_MS = 30 * 60_000L
    const val LOST_HOLD_MS = IntercomListening.GIVE_UP_MS
  }
}

internal object IntercomSockets {
  /** The wait is looked at this often while no connection comes in. */
  const val ACCEPT_TICK_MS = 15_000
  /** An asked room looks more often: it must not stay open for a listener that is gone. */
  const val ASKED_TICK_MS = 1_000
  /** How often a listener shows that it is there, to a room that asks for it. */
  const val SIGN_MS = 5_000L
  /** A live broadcast sends many frames a second, silence included; this long without one means it is gone. */
  const val SILENT_PEER_MS = 5_000
  /** The one byte a listener ever sends after the handshake: its person stopped listening. Older versions send none. */
  private const val GOODBYE = 0x42
  /** Sent only to a room that asked for it ([IntercomFrames.ASKS_SIGNS]): an older one takes any byte for the end. */
  private const val SIGN = 0x41
  /** Closing with unread audio resets the connection, which can overtake the goodbye: give it this long to arrive. */
  private const val GOODBYE_MS = 1_000L

  /** The next connection, or null once [wait] is over. Closing [server] throws, as a plain accept does. */
  @Throws(IOException::class)
  fun accept(server: ServerSocket, wait: IntercomWait, tickMs: Int = ACCEPT_TICK_MS, silent: (String) -> Unit = {}): Socket? {
    server.soTimeout = tickMs
    while (!wait.over) {
      wait.dropSilent().forEach(silent)
      try { return server.accept() } catch (_: SocketTimeoutException) { /* look at the wait again */ }
    }
    return null
  }

  /** After the handshake: reading from a peer that vanished without closing fails instead of waiting for ever. */
  fun expectAudio(socket: Socket, silentMs: Int = SILENT_PEER_MS) { socket.soTimeout = silentMs }

  /** Listener, any thread: stop reading at once, then tell the other Portal and close, off this thread. */
  fun sayGoodbye(socket: Socket, waitMs: Long = GOODBYE_MS) {
    runCatching { socket.shutdownInput() }
    Thread({
      runCatching {
        socket.getOutputStream().run { write(GOODBYE); flush() }
        socket.shutdownOutput()
        Thread.sleep(waitMs)
      }
      runCatching { socket.close() }
    }, "intercom-goodbye").apply { isDaemon = true; start() }
  }

  /** Broadcaster: leaves the sender a moment to say the broadcast is over, then closes, stuck or not. */
  fun closeSoon(socket: Socket, waitMs: Long = GOODBYE_MS) {
    Thread({ runCatching { Thread.sleep(waitMs) }; runCatching { socket.close() } }, "intercom-close")
        .apply { isDaemon = true; start() }
  }

  /** Listener: shows that it is there, at once and every [everyMs], until the connection is over. */
  fun giveSigns(socket: Socket, everyMs: Long = SIGN_MS) {
    Thread({
      runCatching { while (!socket.isClosed) { socket.getOutputStream().run { write(SIGN); flush() }; Thread.sleep(everyMs) } }
    }, "intercom-sign").apply { isDaemon = true; start() }
  }

  /** Broadcaster: blocks until the listener says goodbye (true) or the connection ends without one (false). */
  fun awaitGoodbye(socket: Socket, sign: () -> Unit = {}): Boolean = runCatching {
    val input = socket.getInputStream()
    var said = input.read()
    while (said == SIGN) { sign(); said = input.read() }
    said == GOODBYE
  }.getOrDefault(false)
}
