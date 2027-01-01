/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A tiny, dependency-free HTTP/1.1 server for the [FleetAgentService]. One accept
 * thread hands each connection to a small thread pool; requests are parsed and
 * passed to [handler], whose [Response] is written back with `Connection: close`.
 *
 * Deliberately minimal — it serves the agent's control + file/log endpoints on the
 * home LAN, not arbitrary web traffic — and adds no Gradle dependency, matching
 * the hand-rolled `HttpURLConnection` net code elsewhere in the app
 * ([StoreCatalog]). The actual API lives in [FleetRoutes]; this layer only does
 * sockets, parsing, a LAN-only peer guard, and JSON/binary/streamed responses.
 *
 * `Connection: close` means one request per connection, so request bodies are read
 * lazily (handlers call [Request.bodyText] or [Request.streamBodyTo]) and an unread
 * body simply dies with the socket — no keep-alive framing to get wrong.
 */
class FleetHttpServer internal constructor(
    private val port: Int,
    private val handler: (Request) -> Response,
    /** Opens the listening socket on the port; replaceable so tests can make it fail. */
    private val openSocket: (Int) -> ServerSocket,
    private val log: (String, Throwable?) -> Unit,
    private val acceptRetryMs: Long = ACCEPT_RETRY_MS,
) {
  constructor(port: Int, handler: (Request) -> Response) : this(port, handler, { listenOn(it) },
      { message, error -> if (error == null) Log.i(TAG, message) else Log.w(TAG, message, error) })

  /**
   * Six threads: up to [CallPhones.MAX_PARKED] may be held by phones' background long-polls
   * (Calling 2b), which still leaves four for everything else, as before.
   */
  private val pool = ThreadPoolExecutor(THREADS, THREADS, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(MAX_QUEUED))
  private val lock = Any()
  private var server: ServerSocket? = null
  /** Opened by [stop]: ends the accept thread's waits at once. */
  private val stopped = CountDownLatch(1)
  private val running: Boolean get() = stopped.count > 0
  internal var acceptThread: Thread? = null
    private set

  internal class IncompleteRequestBody : EOFException("Incomplete request body")
  internal class RequestBodyTooLarge : IOException("Request body exceeds text limit")
  internal class RequestBodyTooSlow : IOException("Request body outlasted its time budget")

  class Request(
      val method: String,
      val path: String,
      val query: String,
      val headers: Map<String, String>, // keys lower-cased
      private val input: InputStream,
      val contentLength: Int,
      /** The peer's IP literal (empty in tests); used only for per-address rate limits. */
      val remoteAddress: String = "",
      /** This end of the connection: the address the caller really reached (empty and 0 in tests). */
      val localAddress: String = "",
      val localPort: Int = 0,
      private val clock: () -> Long = ::monotonicMs,
  ) {
    private var consumed = 0

    fun header(name: String): String? = headers[name.lowercase()]

    /** A query-string parameter, URL-decoded (e.g. ?path=%2Fsdcard). */
    fun queryParam(name: String): String? {
      for (pair in query.split('&')) {
        val eq = pair.indexOf('=')
        if (eq <= 0) continue
        if (pair.substring(0, eq) == name) {
          return runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrNull()
        }
      }
      return null
    }

    /** Read the complete remaining body as text; never return a clipped JSON prefix. */
    fun bodyText(maxBytes: Int = 1 * 1024 * 1024): String {
      require(maxBytes >= 0)
      val want = contentLength - consumed
      if (want > maxBytes) throw RequestBodyTooLarge()
      if (want <= 0) return ""
      val buf = ByteArray(want)
      var read = 0
      // A client trickling under the per-read socket timeout would otherwise hold a thread for hours.
      val deadline = clock() + BODY_TEXT_BUDGET_MS
      while (read < want) {
        val n = input.read(buf, read, want - read)
        if (n == -1) throw IncompleteRequestBody()
        read += n
        consumed += n
        if (read < want && clock() > deadline) throw RequestBodyTooSlow()
      }
      return String(buf, 0, read, Charsets.UTF_8)
    }

    /** Stream the full request body to [out] (for uploads); returns bytes copied. */
    fun streamBodyTo(out: OutputStream): Long {
      var remaining = contentLength.toLong() - consumed
      val buf = ByteArray(64 * 1024)
      var total = 0L
      while (remaining > 0) {
        val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
        if (n == -1) throw EOFException("Incomplete upload body")
        // Track consumed input even if the destination write fails, so draining
        // never reads beyond the remaining request body.
        consumed += n
        remaining -= n
        total += n
        out.write(buf, 0, n)
      }
      return total
    }

    /** Discard any body the handler didn't read, so closing the socket doesn't RST
     *  the connection and cost the client our response. Called by the server. Bounded in bytes
     *  and time: a refused 2 GB upload (or one sent a byte at a time) must not keep a thread. */
    internal fun drainRemaining(maxBytes: Int = MAX_DRAIN_BYTES, budgetMs: Long = DRAIN_BUDGET_MS) {
      var remaining = minOf(contentLength - consumed, maxBytes)
      val deadline = clock() + budgetMs
      val buf = ByteArray(64 * 1024)
      while (remaining > 0) {
        val n = input.read(buf, 0, minOf(buf.size, remaining))
        if (n == -1) break
        remaining -= n
        consumed += n
        if (clock() > deadline) break
      }
    }
  }

  /**
   * Either an in-memory JSON body or a streamed one (file/logcat). For a stream,
   * [streamLength] >= 0 sends Content-Length; < 0 relies on `Connection: close`
   * (fine for unknown-length output like logcat).
   */
  class Response
  private constructor(
      val status: Int,
      val contentType: String,
      val extraHeaders: Map<String, String>,
      val jsonBytes: ByteArray?,
      val streamLength: Long,
      val streamWriter: ((OutputStream) -> Unit)?,
      private val onClose: () -> Unit = {},
  ) : Closeable {
    private var closed = false
    @Synchronized override fun close() { if (!closed) { closed = true; onClose() } }
    /** Source-compatible JSON response (what [FleetRoutes] returns everywhere). */
    constructor(
        status: Int,
        json: String,
    ) : this(status, "application/json; charset=utf-8", emptyMap(), json.toByteArray(Charsets.UTF_8), -1, null)

    companion object {
      fun stream(
          status: Int,
          contentType: String,
          length: Long,
          headers: Map<String, String> = emptyMap(),
          onClose: () -> Unit = {},
          writer: (OutputStream) -> Unit,
      ) = Response(status, contentType, headers, null, length, writer, onClose)

      /** A JSON reply with extra headers (e.g. `Retry-After`). */
      fun json(status: Int, json: String, headers: Map<String, String>) =
          Response(status, "application/json; charset=utf-8", headers, json.toByteArray(Charsets.UTF_8), -1, null)

      /** A 204 CORS preflight reply (empty body) for an OPTIONS request. */
      fun preflight() =
          Response(
              204,
              "text/plain",
              mapOf(
                  "Access-Control-Allow-Methods" to "GET, POST, OPTIONS",
                  "Access-Control-Allow-Headers" to "Authorization, Content-Type",
                  "Access-Control-Max-Age" to "600",
              ),
              null,
              0L,
              streamWriter = {},
          )
    }
  }

  /**
   * Starts serving on its own thread, until [stop]: a port that can't be opened (yet) is tried again, and so is one
   * that closed by itself. Once per server; calling it again changes nothing.
   */
  fun start() {
    synchronized(lock) {
      if (acceptThread != null || !running) return
      acceptThread = Thread({ serveUntilStopped() }, "fleet-accept").apply {
        isDaemon = true
        start()
      }
    }
  }

  /** For good: a stopped server is not started again. */
  fun stop() {
    val listening = synchronized(lock) {
      stopped.countDown()
      server
    }
    runCatching { listening?.close() }
    pool.shutdownNow()
  }

  private fun serveUntilStopped() {
    var failures = 0
    while (running) {
      runCatching { openSocket(port) }
          .onSuccess {
            failures = 0
            acceptFrom(it)
          }
          .onFailure {
            val wait = startRetryMs(failures++)
            log("fleet server failed to start on :$port; next try in ${wait / 1000} s", it)
            pause(wait)
          }
    }
  }

  /** Returns once [s] is closed. */
  private fun acceptFrom(s: ServerSocket) {
    val mine = synchronized(lock) { running.also { if (it) server = s } }
    if (!mine) {
      runCatching { s.close() }
      return
    }
    log("fleet agent listening on :$port", null)
    var failures = 0
    while (running && !s.isClosed) {
      val socket = runCatching { s.accept() }.getOrElse {
        if (!running) return
        // One failure (no free file handle, say) must not end the server. A lasting one is logged once a minute,
        // as the socket is then opened anew: it may be broken without being closed.
        if (failures++ % ACCEPT_FAILURES_TO_REOPEN == 0) log("accept failed", it)
        if (failures >= ACCEPT_FAILURES_TO_REOPEN) runCatching { s.close() }
        pause(acceptRetryMs) // always: the close can fail too
        null
      } ?: continue
      failures = 0
      // A full queue (a flood of connections) is shed here instead of piling up sockets.
      runCatching { pool.execute { serve(socket) } }
          .onFailure { runCatching { socket.close() } }
    }
  }

  private fun pause(ms: Long) { stopped.await(ms, TimeUnit.MILLISECONDS) }

  private fun serve(socket: Socket) {
    socket.use {
      // Trusted-LAN appliance management: refuse anything that isn't a private or
      // loopback peer before we even parse. Token auth (FleetRoutes) is the second gate.
      if (!isLanAddress(it.inetAddress)) {
        Log.w(TAG, "rejecting non-LAN peer ${it.inetAddress?.hostAddress}")
        return
      }
      // The whole request head has one deadline, before any auth, so a client that stalls or
      // dribbles header bytes can't park one of the few server threads.
      val source = HeadDeadlineInput(it)
      val input = source.buffered(16 * 1024)
      val out = it.getOutputStream()
      val head = runCatching { readHead(input, ::monotonicMs) }.getOrNull()
      source.headDone()
      it.soTimeout = 30_000
      val origin = corsOrigin(head?.headers?.get("origin"))
      if (head == null) {
        runCatching { writeResponse(out, Response(400, """{"ok":false,"error":"bad_request"}"""), origin) }
        return
      }
      // CORS preflight: the phone remote, served by one Portal, calls other Portals'
      // agents cross-origin (multi-device). Answer OPTIONS here, before auth; only a
      // household page is named in the reply ([corsOrigin]), so a browser stops any other.
      if (head.method == "OPTIONS") {
        runCatching { writeResponse(out, Response.preflight(), origin) }
        return
      }
      val lengthText = head.headers["content-length"]
      if (lengthText != null && (lengthText.isEmpty() || lengthText.any { it !in '0'..'9' })) {
        runCatching { writeResponse(out, Response(400, """{"ok":false,"error":"bad_content_length"}"""), origin) }
        return
      }
      val len = lengthText?.toIntOrNull()
      if (lengthText != null && len == null) {
        runCatching { writeResponse(out, Response(413, """{"ok":false,"error":"body_too_large"}"""), origin) }
        return
      }
      val req = Request(head.method, head.path, head.query, head.headers, input, len ?: 0,
          remoteAddress = it.inetAddress?.hostAddress.orEmpty(),
          localAddress = it.localAddress?.hostAddress.orEmpty(), localPort = it.localPort)
      // Honour Expect: 100-continue (curl sends it for larger uploads) so the
      // client actually sends the body before we try to read it.
      if (req.header("expect")?.contains("100-continue", ignoreCase = true) == true) {
        runCatching { out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII)); out.flush() }
      }
      val resp =
          runCatching { handler(req) }
              .getOrElse {
                requestBodyError(it) ?: run {
                  Log.w(TAG, "handler error", it)
                  Response(500, """{"ok":false,"error":"server_error"}""")
                }
              }
      resp.use {
        val rejected = it.status >= 400
        if (!rejected) runCatching { req.drainRemaining() }
        runCatching { writeResponse(out, it, origin) }
        // The client must receive a rejection before we wait for an upload it
        // might no longer send. Half-close first, then drain to avoid resetting
        // the connection before the client has read the completed response.
        if (rejected) {
          runCatching { socket.shutdownOutput() }
          runCatching { req.drainRemaining() }
        }
      }
    }
  }

  // --- parsing (pure helpers are internal for unit tests) ---------------------

  /** While the head is read, every socket read may wait only for what is left of [HEAD_BUDGET_MS]. */
  private class HeadDeadlineInput(private val socket: Socket) : InputStream() {
    private val source = socket.getInputStream()
    private val deadline = monotonicMs() + HEAD_BUDGET_MS
    private var readingHead = true

    fun headDone() { readingHead = false }

    private fun limitWait() {
      if (!readingHead) return
      val left = deadline - monotonicMs()
      if (left <= 0) throw SocketTimeoutException("Request head outlasted its time budget")
      socket.soTimeout = left.toInt()
    }

    override fun read(): Int { limitWait(); return source.read() }
    override fun read(b: ByteArray, off: Int, len: Int): Int { limitWait(); return source.read(b, off, len) }
    override fun available(): Int = source.available()
    override fun close() = source.close()
  }

  internal data class Head(
      val method: String,
      val path: String,
      val query: String,
      val headers: Map<String, String>,
  )

  internal companion object {
    private const val TAG = "ImmortalFleet"
    private const val MAX_HEAD_BYTES = 64 * 1024
    private const val CRLF_CRLF = 0x0D0A0D0A
    /** Portal HTTP is small on purpose; [MAX_QUEUED] more connections wait, the rest are shed. */
    private const val THREADS = 6
    private const val MAX_QUEUED = 32
    /** A real head arrives in one or two packets; this leaves room for a lost packet on weak WiFi. */
    internal const val HEAD_BUDGET_MS = 5_000L
    internal const val BODY_TEXT_BUDGET_MS = 30_000L
    internal const val MAX_DRAIN_BYTES = 1024 * 1024
    internal const val DRAIN_BUDGET_MS = 5_000L

    private const val ACCEPT_RETRY_MS = 1_000L
    internal const val ACCEPT_FAILURES_TO_REOPEN = 60
    private val START_RETRY_MS = longArrayOf(1_000L, 5_000L, 30_000L, 60_000L)

    /** How long to wait after a failed start that followed [failures] others. */
    internal fun startRetryMs(failures: Int): Long = START_RETRY_MS[failures.coerceIn(0, START_RETRY_MS.size - 1)]

    private fun listenOn(port: Int): ServerSocket {
      val socket = ServerSocket()
      try {
        socket.reuseAddress = true // opening again must not wait for old connections to be forgotten
        socket.bind(InetSocketAddress(port))
        return socket
      } catch (error: Throwable) {
        runCatching { socket.close() }
        throw error
      }
    }

    internal fun monotonicMs(): Long = System.nanoTime() / 1_000_000

    /**
     * The Origin to allow to read a reply: only a page served from the home network or tailnet,
     * by the same rule as pairing and the roster. Null (no permission) for every other page, and
     * for native clients, which send no Origin and need none. Found 2026-12: this was `*`.
     */
    internal fun corsOrigin(origin: String?): String? = origin?.takeIf {
      RemoteRoster.isHouseholdBase(it) &&
          java.net.URI(it).run { rawPath.isNullOrEmpty() && rawQuery == null && rawFragment == null }
    }

    /** Read up to the blank line and parse the request line + headers, within [HEAD_BUDGET_MS]. */
    internal fun readHead(input: InputStream, clock: () -> Long): Head? {
      val deadline = clock() + HEAD_BUDGET_MS
      val headBytes = ByteArrayOutputStream()
      var last4 = 0
      while (true) {
        val b = input.read()
        if (b == -1) return null
        headBytes.write(b)
        last4 = (last4 shl 8) or b
        if (last4 == CRLF_CRLF) break // "\r\n\r\n"
        if (headBytes.size() > MAX_HEAD_BYTES) return null
        if (clock() > deadline) return null
      }
      return parseHead(headBytes.toString("UTF-8"))
    }

    /** Preserve request framing errors when a route also catches JSON parsing failures. */
    internal fun requestBodyError(error: Throwable): Response? = when (error) {
      is IncompleteRequestBody -> Response(400, """{"ok":false,"error":"incomplete_body"}""")
      is RequestBodyTooLarge -> Response(413, """{"ok":false,"error":"body_too_large"}""")
      is RequestBodyTooSlow -> Response(408, """{"ok":false,"error":"body_timeout"}""")
      else -> null
    }

    /** Parse the request line + headers (text up to and including the blank line). */
    internal fun parseHead(text: String): Head? {
      val lines = text.split("\r\n")
      val requestLine = lines.firstOrNull()?.trim().orEmpty()
      val parts = requestLine.split(" ")
      if (parts.size < 2) return null
      val method = parts[0].uppercase()
      val target = parts[1]
      val q = target.indexOf('?')
      val path = if (q >= 0) target.substring(0, q) else target
      val query = if (q >= 0) target.substring(q + 1) else ""
      val headers = mutableMapOf<String, String>()
      for (i in 1 until lines.size) {
        val line = lines[i]
        if (line.isEmpty()) break
        val c = line.indexOf(':')
        if (c <= 0) continue
        headers[line.substring(0, c).trim().lowercase()] = line.substring(c + 1).trim()
      }
      return Head(method, path, query, headers)
    }

    /** Loopback / private (10/8, 172.16/12, 192.168/16) / link-local (169.254) only. */
    internal fun isLanAddress(addr: InetAddress?): Boolean =
        addr != null &&
            (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress)

    private fun reason(code: Int): String =
        when (code) {
          200 -> "OK"
          304 -> "Not Modified"
          400 -> "Bad Request"
          401 -> "Unauthorized"
          403 -> "Forbidden"
          404 -> "Not Found"
          405 -> "Method Not Allowed"
          406 -> "Not Acceptable"
          408 -> "Request Timeout"
          409 -> "Conflict"
          413 -> "Payload Too Large"
          500 -> "Internal Server Error"
          429 -> "Too Many Requests"
          503 -> "Service Unavailable"
          507 -> "Insufficient Storage"
          else -> "OK"
        }
  }

  private fun writeResponse(out: OutputStream, resp: Response, allowedOrigin: String?) {
    val header =
        buildString {
          append("HTTP/1.1 ${resp.status} ${reason(resp.status)}\r\n")
          append("Content-Type: ${resp.contentType}\r\n")
          // Lets another household Portal's page (multi-device) read the reply. The LAN peer
          // guard + bearer token are the real gates; CORS is only a browser read-policy.
          allowedOrigin?.let { append("Access-Control-Allow-Origin: $it\r\n") }
          append("Vary: ${listOfNotNull(resp.extraHeaders["Vary"], "Origin").joinToString(", ")}\r\n")
          for ((k, v) in resp.extraHeaders) if (k != "Vary") append("$k: $v\r\n")
          if (resp.jsonBytes != null) append("Content-Length: ${resp.jsonBytes.size}\r\n")
          else if (resp.streamLength >= 0) append("Content-Length: ${resp.streamLength}\r\n")
          append("Connection: close\r\n\r\n")
        }
    out.write(header.toByteArray(Charsets.US_ASCII))
    if (resp.jsonBytes != null) out.write(resp.jsonBytes) else resp.streamWriter?.invoke(out)
    out.flush()
  }
}
