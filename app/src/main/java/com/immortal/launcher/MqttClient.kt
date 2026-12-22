/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * A minimal MQTT 3.1.1 client over a raw socket — no Gradle dependency, matching the
 * hand-rolled net code elsewhere in the app ([FleetHttpServer], [SnapcastControlClient],
 * [MaWebSocket]). Just what the HA MQTT-Discovery publisher needs: CONNECT (with auth +
 * last-will), QoS-0 PUBLISH (retained), SUBSCRIBE, and PINGREQ.
 *
 * Blocking by design: [connect] and [readPacket] block, so drive them from a worker
 * thread (see [MqttPublisher]). Writes ([publish]/[subscribe]/[ping]) are synchronized so
 * the ping thread and the state-publishing threads can't interleave a packet on the wire
 * while the read loop runs on its own thread.
 */
class MqttClient(
    private val host: String,
    private val port: Int,
    private val clientId: String,
    private val username: String,
    private val password: String,
    private val will: Will?,
    private val tls: Tls? = null,
    /** Where a skipped oversized packet is reported (once per connection). */
    private val log: (String) -> Unit = { android.util.Log.w(TAG, it) },
) {
  /**
   * TLS options. [validateCert] off uses a trust-all manager and skips hostname checks — only
   * for self-signed brokers on a trusted LAN, never the public internet.
   */
  data class Tls(val validateCert: Boolean)

  /** A retained last-will, published by the broker if we drop without a clean DISCONNECT. */
  data class Will(val topic: String, val payload: String, val retain: Boolean)

  /** A decoded incoming control packet. [type] is the high nibble (e.g. 0x30 = PUBLISH). */
  data class Packet(val type: Int, val flags: Int, val body: ByteArray)

  /** The TCP socket, set before it connects so [close] can end an attempt, and the TLS one around it. */
  @Volatile private var socket: Socket? = null
  @Volatile private var tlsSocket: SSLSocket? = null
  private val state = Object() // guards closed/pongs; never held across I/O
  private var closed = false
  private var pings = 0L // guarded by writeLock
  private var pongs = 0L
  private var out: OutputStream? = null
  private var inp: InputStream? = null
  private var reader = MqttPacketReader(log = log)
  private val writeLock = Any()
  private var packetId = 0

  /** CONNACK return code of a [connect] the broker answered with no; null when it never answered. */
  @Volatile var refusal: Int? = null
    private set

  /**
   * Open the socket and complete the MQTT handshake. Returns true on CONNACK accepted. Every step
   * has a time limit, so something that accepts TCP but never answers can't hold the caller, and
   * [close] from another thread ends the attempt at once.
   */
  fun connect(keepAliveSec: Int, connectTimeoutMs: Int = 8000): Boolean {
    // Plain TCP first; the TLS handshake can only run once the socket is connected.
    val raw = Socket()
    synchronized(state) {
      if (closed) throw SocketException("closed before connecting")
      socket = raw
    }
    raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
    raw.tcpNoDelay = true
    raw.soTimeout = connectTimeoutMs
    val s = if (tls != null) wrapTls(raw, connectTimeoutMs) else raw
    out = BufferedOutputStream(s.getOutputStream())
    inp = BufferedInputStream(s.getInputStream())
    reader = MqttPacketReader(log = log)
    sendConnect(keepAliveSec)
    val ack = readPacket() ?: return false
    // CONNACK (0x20): byte[1] is the return code; 0 = accepted.
    val accepted = ack.type == 0x20 && ack.body.size >= 2 && ack.body[1].toInt() == 0
    if (!accepted && ack.type == 0x20 && ack.body.size >= 2) refusal = ack.body[1].toInt() and 0xff
    // From here the pinger draws an answer well inside the keep-alive; longer silence is a dead link.
    if (accepted) s.soTimeout = keepAliveSec * 1000 + READ_GRACE_MS
    return accepted
  }

  /**
   * Wrap a connected socket in TLS over [host]. With [Tls.validateCert] on we set the HTTPS
   * endpoint-identification algorithm so the JSSE checks the hostname too (an SSLSocket alone
   * verifies the chain but not the name); off, we trust everything for self-signed LAN setups.
   */
  private fun wrapTls(raw: Socket, handshakeTimeoutMs: Int): SSLSocket {
    val opts = tls!!
    val ctx = SSLContext.getInstance("TLS")
    if (opts.validateCert) {
      ctx.init(null, null, null) // platform default trust managers
    } else {
      ctx.init(null, arrayOf<TrustManager>(TrustAll), java.security.SecureRandom())
    }
    val ssl = ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket
    tlsSocket = ssl
    ssl.soTimeout = handshakeTimeoutMs
    ssl.useClientMode = true
    if (opts.validateCert) {
      ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
    }
    ssl.startHandshake()
    return ssl
  }

  /** Accepts any certificate. Used only when the user opts out of validation for a self-signed broker. */
  private object TrustAll : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}

    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
  }

  /** QoS-0 publish. [retain] tells the broker to keep it as the topic's last value. */
  fun publish(topic: String, payload: String, retain: Boolean) =
      publish(topic, payload.toByteArray(Charsets.UTF_8), retain)

  fun publish(topic: String, payload: ByteArray, retain: Boolean) {
    val header = 0x30 or (if (retain) 0x01 else 0x00) // PUBLISH, QoS 0
    sendPacket(header, encString(topic) + payload)
  }

  /** Subscribe to [topicFilter] at QoS 0 (SUBACK is consumed by the read loop). */
  fun subscribe(topicFilter: String) {
    val id = nextPacketId()
    sendPacket(0x82, encShort(id) + encString(topicFilter) + byteArrayOf(0x00))
  }

  /** Send a PINGREQ and return its number, for [awaitPong] or to compare with [pongReceived]. */
  fun ping(): Long =
      synchronized(writeLock) {
        sendPacket(0xC0, EMPTY)
        ++pings
      }

  /**
   * The read loop saw a PINGRESP. Returns how many have arrived: a broker answers in order, so once
   * this reaches a ping's number it has also handled everything written before that ping.
   */
  fun pongReceived(): Long = synchronized(state) { (++pongs).also { state.notifyAll() } }

  /** Wait until ping number [ping] is answered. False when time runs out or the link is closed. */
  fun awaitPong(ping: Long, timeoutMs: Long): Boolean {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000
    synchronized(state) {
      while (pongs < ping && !closed) {
        val left = (deadline - System.nanoTime()) / 1_000_000
        if (left <= 0) return false
        state.wait(left)
      }
      return pongs >= ping
    }
  }

  fun disconnect() = runCatching { sendPacket(0xE0, EMPTY) }.let {}

  /**
   * Drop the link now, from any thread but the main one, even while another thread is stuck writing
   * or connecting. The TCP socket goes first: closing the TLS one alone could wait for that write.
   */
  fun close() {
    synchronized(state) {
      closed = true
      state.notifyAll()
    }
    runCatching { socket?.close() }
    runCatching { tlsSocket?.close() }
  }

  /**
   * Read one full control packet, blocking. Returns null on a clean EOF or a malformed length.
   * Packets over [MqttPacketReader.MAX_PACKET_BYTES] are skipped, not returned (see there).
   */
  fun readPacket(): Packet? {
    val i = inp ?: return null
    return reader.read(i)
  }

  /** Parse a PUBLISH packet's body into (topic, payload). */
  fun parsePublish(pkt: Packet): Pair<String, ByteArray> {
    val qos = (pkt.flags and 0x06) shr 1
    val b = pkt.body
    val topicLen = ((b[0].toInt() and 0xff) shl 8) or (b[1].toInt() and 0xff)
    val topic = String(b, 2, topicLen, Charsets.UTF_8)
    var idx = 2 + topicLen
    if (qos > 0) idx += 2 // skip the packet id we don't need at QoS 0
    return topic to b.copyOfRange(idx, b.size)
  }

  // --- packet construction ----------------------------------------------------

  private fun sendConnect(keepAliveSec: Int) {
    var flags = 0x02 // clean session
    will?.let {
      flags = flags or 0x04 // will flag (will QoS stays 0)
      if (it.retain) flags = flags or 0x20
    }
    if (username.isNotBlank()) flags = flags or 0x80
    if (password.isNotBlank()) flags = flags or 0x40

    val varHeader =
        encString("MQTT") +
            byteArrayOf(0x04) + // protocol level 4 = MQTT 3.1.1
            byteArrayOf(flags.toByte()) +
            encShort(keepAliveSec)

    var payload = encString(clientId)
    will?.let { payload += encString(it.topic) + encString(it.payload) }
    if (username.isNotBlank()) payload += encString(username)
    if (password.isNotBlank()) payload += encString(password)

    sendPacket(0x10, varHeader + payload)
  }

  private fun sendPacket(header: Int, body: ByteArray) {
    synchronized(writeLock) {
      val o = out ?: return
      o.write(header)
      o.write(MqttRemainingLength.encode(body.size))
      o.write(body)
      o.flush()
    }
  }

  private fun nextPacketId(): Int {
    packetId = (packetId % 65535) + 1
    return packetId
  }

  // --- wire helpers -----------------------------------------------------------

  /** MQTT string: 2-byte big-endian length prefix + UTF-8 bytes. */
  private fun encString(s: String): ByteArray {
    val b = s.toByteArray(Charsets.UTF_8)
    return encShort(b.size) + b
  }

  private fun encShort(v: Int): ByteArray =
      byteArrayOf(((v shr 8) and 0xff).toByte(), (v and 0xff).toByte())

  private companion object {
    const val TAG = "ImmortalMqtt"
    val EMPTY = ByteArray(0)
    const val READ_GRACE_MS = 15_000
  }
}
