/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/**
 * A small Home Assistant on this machine: HTTPS, `/api/states` and the websocket conversation. A test changes the fields
 * to make it refuse, hang or repeat itself.
 */
internal class RoomLookFakeHa(private val token: String = TOKEN, private val certificate: RoomLookCertificate = RoomLookCertificate.local) : Closeable {
  /** One open websocket. */
  private inner class Line(private val socket: Socket) {
    @Synchronized fun send(text: String) = frame(TEXT, text.toByteArray())

    @Synchronized fun frame(kind: Int, bytes: ByteArray) {
      val out = socket.getOutputStream()
      out.write(FINAL or kind)
      if (bytes.size < SHORT) out.write(bytes.size) else { out.write(SHORT); out.write(bytes.size shr 8); out.write(bytes.size and 0xFF) }
      out.write(bytes)
      out.flush()
    }

    fun close() = socket.close()
  }

  private val server = certificate.server.serverSocketFactory.createServerSocket(0, 50, InetAddress.getByName(RoomLookCertificate.HOST))
  val base = "https://${RoomLookCertificate.HOST}:${server.localPort}"
  private val lines = CopyOnWriteArrayList<Line>()
  private val sockets = CopyOnWriteArrayList<Socket>()

  /** Every request line and every websocket message type, in order. */
  val seen = CopyOnWriteArrayList<String>()
  /** The state of the button, as `/api/states/<button>` tells it. */
  @Volatile var state = "unknown"
  @Volatile var states: JSONArray = JSONArray()
  @Volatile var tokenUser: String = "f".repeat(32)
  /** Any of "upgrade", "auth" and "state": never answered. */
  @Volatile var silent: Set<String> = emptySet()
  /** Only an administrator's token may use triggers. */
  @Volatile var admin = true

  val connects: Int get() = seen.count { it == UPGRADE }
  val open: Int get() = lines.size

  init {
    thread(isDaemon = true) {
      while (!server.isClosed) {
        val socket = try { server.accept() } catch (_: IOException) { break }
        sockets += socket
        thread(isDaemon = true) { try { socket.use(::serve) } catch (_: IOException) { /* the client went away */ } }
      }
    }
  }

  override fun close() {
    server.close()
    sockets.forEach { it.close() }
  }

  fun dropEveryone() = lines.forEach { it.close() }

  /** The button was pressed [at] by [user], as every subscriber is told. */
  fun press(at: String, user: String?, parent: String? = null, before: String = state) {
    state = at
    tell(at, user, parent, before)
  }

  /** The message alone, whatever the state is. */
  fun tell(at: String, user: String?, parent: String? = null, before: String = "unknown") {
    val change = JSONObject().put("entity_id", RoomLookFixtures.BUTTON)
    val from = JSONObject().put("state", before)
    val to = JSONObject().put("state", at).put("context", JSONObject().put("id", "c").put("parent_id", parent ?: JSONObject.NULL)
        .put("user_id", user ?: JSONObject.NULL))
    val event = if (admin) JSONObject().put("variables", JSONObject().put("trigger", change.put("from_state", from).put("to_state", to)))
        else JSONObject().put("data", change.put("old_state", from).put("new_state", to))
    val id = if (admin) DoorbellSocketProtocol.TRIGGER_ID else DoorbellSocketProtocol.EVENTS_ID
    lines.forEach { it.send(JSONObject().put("id", id).put("type", "event").put("event", event).toString()) }
  }

  private fun serve(socket: Socket) {
    val input = socket.getInputStream()
    val head = generateSequence { line(input).ifEmpty { null } }.toList()
    val path = head.firstOrNull()?.split(" ")?.getOrNull(1) ?: return
    val headers = head.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
    if (path == "/api/websocket") return talk(socket, input, headers)
    seen += "GET $path"
    if ("state" in silent) return hang(input)
    if (headers["authorization"] != "Bearer $token") return reply(socket, 401, "")
    when (path) {
      "/api/states" -> reply(socket, 200, states.toString())
      "/api/states/${RoomLookFixtures.BUTTON}" -> reply(socket, 200, JSONObject().put("state", state).toString())
      else -> reply(socket, 404, "")
    }
  }

  private fun reply(socket: Socket, status: Int, body: String) {
    val bytes = body.toByteArray()
    socket.getOutputStream().apply {
      write("HTTP/1.1 $status fixture\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
      write(bytes)
      flush()
    }
  }

  /** Until the client gives up. */
  private fun hang(input: InputStream) { while (input.read() >= 0) Unit }

  private fun talk(socket: Socket, input: InputStream, headers: Map<String, String>) {
    seen += UPGRADE
    if ("upgrade" in silent) return hang(input)
    val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
        .digest((headers["sec-websocket-key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
    socket.getOutputStream().apply {
      write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
          "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray())
      flush()
    }
    val line = Line(socket)
    if ("auth" !in silent) line.send("""{"type":"auth_required"}""")
    try {
      while (true) {
        val (kind, bytes) = frame(input) ?: return
        when (kind) {
          TEXT -> answer(line, JSONObject(String(bytes)))
          PING -> line.frame(PONG, bytes)
          CLOSE -> return
        }
      }
    } finally {
      lines -= line
    }
  }

  private fun answer(line: Line, msg: JSONObject) {
    val type = msg.getString("type")
    seen += type
    fun result(ok: Boolean, value: JSONObject = JSONObject()) =
        line.send(JSONObject().put("id", msg.getInt("id")).put("type", "result").put("success", ok).put("result", value).toString())
    when (type) {
      "auth" -> line.send(if (msg.getString("access_token") == token) """{"type":"auth_ok"}""" else """{"type":"auth_invalid"}""")
      "auth/current_user" -> result(true, JSONObject().put("id", tokenUser))
      "subscribe_trigger" -> { if (admin) lines += line; result(admin) }
      "subscribe_events" -> { lines += line; result(true) }
    }
  }

  private fun line(input: InputStream): String {
    val text = StringBuilder()
    while (true) when (val c = input.read()) {
      -1, '\n'.code -> return text.toString().trimEnd('\r')
      else -> text.append(c.toChar())
    }
  }

  /** One frame from the client, which masks all of them. */
  private fun frame(input: InputStream): Pair<Int, ByteArray>? {
    val kind = input.read().also { if (it < 0) return null } and 0x0F
    val short = input.read() and 0x7F
    val size = if (short == SHORT) (input.read() shl 8) or input.read() else short
    val mask = ByteArray(4) { input.read().toByte() }
    return kind to ByteArray(size) { i -> (input.read() xor mask[i % 4].toInt()).toByte() }
  }

  companion object {
    const val TOKEN = "fixture-token"
    private const val UPGRADE = "GET /api/websocket"
    private const val FINAL = 0x80
    private const val TEXT = 1
    private const val CLOSE = 8
    private const val PING = 9
    private const val PONG = 10
    /** Up to here a frame tells its size in one byte; as a size it announces two more. */
    private const val SHORT = 126
  }
}
