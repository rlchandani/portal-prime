/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A dependency-free, server-less LAN audio link for the Portal-to-Portal intercom. One device [broadcasts][startBroadcast] (mic → TCP), another
 * [listens][startListening] (TCP → speaker). 16-bit mono PCM at 16 kHz over TCP on the local
 * network — no signalling server, no GMS, no library. Every connection first passes the mutual
 * household-key [IntercomHandshake]; audio then flows only as AES-GCM frames under that
 * session's key ([IntercomSealingOutputStream]). Unproven peers get no audio and play nothing.
 *
 * Uses the handset mic (RECORD_AUDIO); the far-field array needs a Meta-signed
 * permission Immortal can't hold, but the handset mic is fine for one room.
 */
class LanAudio {
  private val TAG = "ImmortalIntercom"
  // Distinct from FleetConfig.DEFAULT_PORT (8723): on provisioned/remote-paired
  // devices FleetAgentService already binds that port at launch, so reusing it
  // here would make ServerSocket(PORT) in startBroadcast() fail to bind.
  val PORT = 8724
  private val SAMPLE_RATE = 16000
  private val CONNECT_TIMEOUT_MS = 5000
  /** At a room that closes soon: better a second try than a long one. */
  private val RECONNECT_TIMEOUT_MS = 2000
  /** Concurrent authenticated listeners per broadcast (each opens its own mic capture). */
  private val MAX_LISTENERS = 3
  /** Concurrent unauthenticated handshakes; each is bounded by [IntercomHandshake.TIMEOUT_MS]. */
  private val MAX_PENDING_HANDSHAKES = 4

  private val SLOT_TRIES = 10
  private val SLOT_WAIT_MS = 100L
  private val PAUSE_SLICE_MS = 200L

  private val sessions = LanAudioSessions()

  /** Whether the running broadcast is being ended by a person; each broadcast has its own. */
  @Volatile private var onPurpose = AtomicBoolean()

  val isActive: Boolean get() = sessions.isActive

  @Volatile private var broadcastWait: IntercomWait? = null

  /** The Portals that listen to this room's broadcast, or are about to come back to it. */
  internal val listeners: Set<String> get() = if (isActive) broadcastWait?.listeners.orEmpty() else emptySet()

  /** Why the last session ended by itself, or null: stopped here, or simply disconnected. */
  @Volatile internal var ended: LanAudioEnd? = null
    private set

  /** Capture the mic and stream it to every household Portal (up to [MAX_LISTENERS]) that connects.
   * [onState] reports whether the listening socket bound, so the UI doesn't claim
   * it's broadcasting when the port couldn't be opened (e.g. already in use). [asked]: another room asked for it and
   * someone here allowed it, so it ends soon after the listener is gone, whatever message got lost ([IntercomWait]). */
  internal fun startBroadcast(credentials: IntercomCredentials, asked: Boolean = false, onState: (Boolean) -> Unit = {}) {
    ended = null
    val session = sessions.start()
    val onPurpose = AtomicBoolean().also { this.onPurpose = it }
    val wait = IntercomWait(asked = asked) { SystemClock.elapsedRealtime() }.also { broadcastWait = it }
    val handshake = IntercomHandshake(credentials,
        broadcast = ByteArray(IntercomHandshake.BROADCAST_ID).also(SecureRandom()::nextBytes))
    val replay = HouseholdMessage.ReplayGuard()
    val slots = IntercomSlots(MAX_PENDING_HANDSHAKES, MAX_LISTENERS)
    val live = ConcurrentHashMap<String, LanAudioSessions.Session.Resource>()
    Thread {
      try {
        if (!session.isActive) return@Thread
        val server = runCatching { ServerSocket() }
            .onFailure {
              if (session.isActive) Log.w(TAG, "broadcast bind failed on :$PORT", it)
            }.getOrNull()
        if (server == null) {
          if (session.isActive) {
            sessions.finish(session)
            onState(false)
          }
          return@Thread
        }
        // Own the unbound socket first: a retired worker must never claim the new session's port.
        val ownedServer = session.own { server.close() } ?: return@Thread
        try {
          val bound = runCatching {
            ownedServer.start { server.bind(InetSocketAddress(PORT)) }
          }.onFailure {
            if (session.isActive) Log.w(TAG, "broadcast bind failed on :$PORT", it)
          }.getOrDefault(false)
          if (!bound) {
            if (session.isActive) {
              sessions.finish(session)
              onState(false)
            }
            return@Thread
          }
          if (!session.isActive) return@Thread
          onState(true)
          while (session.isActive) {
            val socket = IntercomSockets.accept(server, wait,
                if (asked) IntercomSockets.ASKED_TICK_MS else IntercomSockets.ACCEPT_TICK_MS) { peer -> live.remove(peer)?.close() }
            if (socket == null) {
              Log.i(TAG, "broadcast ended: nobody listens any more")
              if (session.isActive) ended = LanAudioEnd.NOBODY_LISTENED
              break
            }
            val ownedSocket = session.own { if (onPurpose.get()) IntercomSockets.closeSoon(socket) else socket.close() } ?: break
            if (!slots.tryBeginHandshake()) {
              Log.w(TAG, "intercom connection refused: too many pending handshakes")
              ownedSocket.close()
              continue
            }
            // Each listener and microphone belongs to this exact broadcast session.
            Thread {
              try {
                serveListener(session, socket, ownedSocket, handshake, replay, slots, wait, live, onPurpose, asked)
              } catch (error: Throwable) {
                if (session.isActive) Log.w(TAG, "mic pump ended", error)
              } finally {
                ownedSocket.close()
              }
            }.apply { isDaemon = true; start() }
          }
        } finally {
          ownedServer.close()
        }
      } catch (error: Throwable) {
        if (session.isActive) Log.w(TAG, "broadcast failed", error)
      } finally {
        sessions.finish(session)
      }
    }.apply { isDaemon = true; start() }
  }

  private fun serveListener(
      session: LanAudioSessions.Session,
      socket: Socket,
      ownedSocket: LanAudioSessions.Session.Resource,
      handshake: IntercomHandshake,
      replay: HouseholdMessage.ReplayGuard,
      slots: IntercomSlots,
      wait: IntercomWait,
      live: ConcurrentHashMap<String, LanAudioSessions.Session.Resource>,
      onPurpose: AtomicBoolean,
      asked: Boolean,
  ) {
    val result = try {
      if (!session.isActive) return
      handshake.asBroadcaster(socket, replay)
    } finally {
      slots.endHandshake()
    }
    if (result !is IntercomHandshake.Result.Accepted) {
      if (session.isActive) logRejected(result, socket)
      return
    }
    val peer = result.peerId ?: socket.inetAddress?.hostAddress.orEmpty()
    // It reconnected: its old connection may be stuck on a dead network for minutes, holding a microphone and a slot.
    val replaced = live.put(peer, ownedSocket)?.also { it.close() } != null
    if (!slots.tryBeginListener() && !(replaced && retrySlot(slots))) {
      live.remove(peer, ownedSocket)
      Log.w(TAG, "intercom listener refused: $MAX_LISTENERS already connected")
      return
    }
    val visit = wait.joined(peer)
    val goodbye = AtomicBoolean()
    Thread({
      if (IntercomSockets.awaitGoodbye(socket) { wait.sign(peer) }) { goodbye.set(true); ownedSocket.close() }
    }, "intercom-peer").apply { isDaemon = true; start() }
    try {
      if (session.isActive) {
        val sealed = IntercomSealingOutputStream(socket.getOutputStream(), result.sessionKey)
        if (asked) sealed.askForSigns()
        pumpMicTo(session, sealed)
        // Say it is over, or the listener takes the silence for a lost connection and goes on trying.
        if (!session.isActive && onPurpose.get()) { sealed.end(); socket.close() }
      }
    } finally {
      wait.left(visit, goodbye.get())
      live.remove(peer, ownedSocket)
      slots.endListener()
    }
  }

  /** The replaced connection gives its slot back as soon as its thread notices the close. */
  private fun retrySlot(slots: IntercomSlots): Boolean = (1..SLOT_TRIES).any { Thread.sleep(SLOT_WAIT_MS); slots.tryBeginListener() }

  private fun logRejected(result: IntercomHandshake.Result, socket: Socket) {
    val reason = (result as? IntercomHandshake.Result.Rejected)?.reason
    Log.w(TAG, "intercom handshake rejected ($reason) from ${socket.inetAddress?.hostAddress}")
  }

  private fun pumpMicTo(session: LanAudioSessions.Session, out: OutputStream) {
    if (!session.isActive) return
    // "Hey Jarvis" listening steps aside while this room broadcasts.
    com.immortal.launcher.jarvis.wake.MicClaims.claim().use { pumpClaimedMicTo(session, out) }
  }

  private fun pumpClaimedMicTo(session: LanAudioSessions.Session, out: OutputStream) {
    val minBuf = AudioRecord.getMinBufferSize(
        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val rec = AudioRecord(
        MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 4096))
    val ownedMic = session.own {
      runCatching { rec.stop() }
      runCatching { rec.release() }
    } ?: return
    try {
      if (!ownedMic.start { rec.startRecording() }) return
      val buf = ByteArray(2048)
      while (session.isActive) {
        val n = rec.read(buf, 0, buf.size)
        if (n > 0 && session.isActive) out.write(buf, 0, n) else break
      }
    } finally {
      ownedMic.close()
    }
  }

  /** A proven connection to a broadcasting Portal. */
  private class Link(val socket: Socket, val owned: LanAudioSessions.Session.Resource, val key: ByteArray,
      /** Closing it now is the person's doing: say goodbye ([IntercomSockets.sayGoodbye]). */
      val leaving: AtomicBoolean,
      /** Which broadcast it is ([IntercomHandshake]). */
      val broadcast: String?)

  /**
   * Connect to [host] and, once both sides prove the household key, play its sealed audio. [onState] reports the first
   * connect+handshake; from then on a lost stream is told through [onLink] at once and tried
   * again ([IntercomListening]) until [stop] or until it ends for good ([ended]). Callbacks come from a worker thread.
   */
  internal fun startListening(host: String, credentials: IntercomCredentials,
      onLink: (LanLink) -> Unit = {}, onState: (Boolean) -> Unit) {
    ended = null
    val session = sessions.start(listening = true)
    val handshake = IntercomHandshake(credentials)
    val roomCloses = AtomicBoolean()
    val until = SystemClock.elapsedRealtime() + IntercomListening.LIMIT_MS
    Thread {
      try {
        IntercomListening(
            active = { session.isActive },
            connect = { connect(session, host, handshake, if (roomCloses.get()) RECONNECT_TIMEOUT_MS else CONNECT_TIMEOUT_MS) },
            play = { link -> play(session, link, until) { roomCloses.set(true); IntercomSockets.giveSigns(link.socket) } },
            roomCloses = roomCloses::get,
            pause = { ms ->
              val next = SystemClock.elapsedRealtime() + ms
              while (session.isActive && SystemClock.elapsedRealtime() < next) Thread.sleep(PAUSE_SLICE_MS)
            },
            now = { SystemClock.elapsedRealtime() },
            same = { a, b -> a.broadcast == b.broadcast },
            leave = { it.owned.close() }, // says goodbye: that broadcast must not wait for us
            tell = { if (session.isActive) onLink(it) },
        ).run { ok ->
          if (!ok) sessions.finish(session)
          onState(ok)
        }?.let { if (session.isActive) ended = it }
      } finally {
        sessions.finish(session)
      }
    }.apply { isDaemon = true; start() }
  }

  private fun connect(session: LanAudioSessions.Session, host: String, handshake: IntercomHandshake, timeoutMs: Int): Link? {
    val socket = runCatching { Socket() }.getOrNull() ?: return null
    val leaving = AtomicBoolean()
    // Own the pending socket before connect, so stop can interrupt its blocking IO.
    val owned = session.own { if (leaving.get()) IntercomSockets.sayGoodbye(socket) else socket.close() } ?: return null
    // Nothing is played until the broadcaster proves it holds the household key.
    val result = runCatching {
      socket.connect(InetSocketAddress(host, PORT), timeoutMs)
      handshake.asListener(socket).also { IntercomSockets.expectAudio(socket) }
    }.getOrNull()
    if (result is IntercomHandshake.Result.Accepted) {
      leaving.set(true)
      return Link(socket, owned, result.sessionKey, leaving, result.broadcast)
    }
    if (result != null && session.isActive) logRejected(result, socket)
    owned.close()
    return null
  }

  /** Plays [link] until it breaks, the session stops, its time is over, or the other room ends the broadcast (true). */
  private fun play(session: LanAudioSessions.Session, link: Link, until: Long, asked: () -> Unit): Boolean {
    var input: IntercomOpeningInputStream? = null
    val goesOn = { session.isActive && SystemClock.elapsedRealtime() < until }
    runCatching { playFrom(session, IntercomOpeningInputStream(link.socket.getInputStream(), link.key, asked).also { input = it }, goesOn) }
        .onFailure { if (session.isActive) Log.w(TAG, "listening interrupted", it) }
    if (goesOn()) link.leaving.set(false) // it broke; nobody left
    link.owned.close()
    return input?.ended == true
  }

  private fun playFrom(session: LanAudioSessions.Session, input: InputStream, goesOn: () -> Boolean) {
    if (!session.isActive) return
    val minBuf = AudioTrack.getMinBufferSize(
        SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(maxOf(minBuf, 4096))
        .setTransferMode(AudioTrack.MODE_STREAM).build()
    val ownedPlayback = session.own {
      runCatching { track.stop() }
      runCatching { track.release() }
    } ?: return
    try {
      if (!ownedPlayback.start { track.play() }) return
      LanPcmStream.copy16BitMono(input, goesOn) { buffer, offset, count ->
        track.write(buffer, offset, count)
      }
    } finally {
      ownedPlayback.close()
    }
  }

  /**
   * Stop broadcasting/listening and release sockets (including streams) and audio. Idempotent. [onPurpose]: a person
   * ended it, so listeners are told it is over; false when the page merely went away (an alarm opened, say): they take
   * it for a lost connection, and are alerted.
   */
  fun stop(onPurpose: Boolean = true) {
    this.onPurpose.set(onPurpose)
    sessions.stop()
  }
}
