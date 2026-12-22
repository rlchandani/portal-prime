/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which pages may read a Portal's replies, and how long a slow client may hold a thread: over real sockets. */
class FleetHttpServerPolicyTest {
  private val phonePage = "http://192.168.1.20:8723"

  private fun <T> withServer(
      respond: () -> FleetHttpServer.Response = { FleetHttpServer.Response(200, "{}") },
      block: (Int) -> T,
  ): T {
    // start() logs through android.util.Log, so accept here and use the server's own connection code.
    val server = FleetHttpServer(0) { respond() }
    val serve = FleetHttpServer::class.java.getDeclaredMethod("serve", Socket::class.java).apply { isAccessible = true }
    ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { listener ->
      thread(isDaemon = true) {
        while (true) serve.invoke(server, runCatching { listener.accept() }.getOrNull() ?: break)
      }
      try { return block(listener.localPort) } finally { server.stop() }
    }
  }

  private fun exchange(port: Int, origin: String?, method: String = "GET"): Pair<Int, Map<String, List<String>>> =
      Socket("127.0.0.1", port).use { socket ->
        socket.soTimeout = 5_000
        val line = origin?.let { "Origin: $it\r\n" }.orEmpty()
        socket.getOutputStream().write("$method /info HTTP/1.1\r\nHost: portal\r\n$line\r\n".toByteArray())
        val lines = socket.getInputStream().bufferedReader().readText().substringBefore("\r\n\r\n").split("\r\n")
        lines[0].split(' ')[1].toInt() to lines.drop(1).groupBy({ it.substringBefore(':').lowercase() }, { it.substringAfter(": ") })
      }

  @Test fun householdPagesMayReadReplies() = withServer { port ->
    listOf(phonePage, "http://10.0.0.5:8723", "http://100.101.7.3:8723", "http://den.local:8723",
        "https://den.tail1234.ts.net").forEach { origin ->
      for (method in listOf("GET", "OPTIONS")) {
        val (_, headers) = exchange(port, origin, method)
        assertEquals("$method $origin", listOf(origin), headers["access-control-allow-origin"])
        assertEquals(listOf("Origin"), headers["vary"])
      }
    }
  }

  @Test fun otherPagesGetNoPermission() = withServer { port ->
    listOf("https://evil.example", "http://8.8.8.8", "null", "http://192.168.1.20.evil.example",
        "http://user@192.168.1.20", "http://192.168.1.20/page", "file://192.168.1.20", null).forEach { origin ->
      for (method in listOf("GET", "OPTIONS")) {
        val (_, headers) = exchange(port, origin, method)
        assertFalse("$method $origin", "access-control-allow-origin" in headers)
        assertEquals(listOf("Origin"), headers["vary"])
      }
    }
  }

  /** Portal Toolkit and fleetctl send no Origin, and the page's own Portal needs no permission. */
  @Test fun nativeClientsAndPreflightsKeepWorking() = withServer { port ->
    assertEquals(200, exchange(port, null).first)
    val (status, headers) = exchange(port, phonePage, "OPTIONS")
    assertEquals(204, status)
    assertEquals(listOf("GET, POST, OPTIONS"), headers["access-control-allow-methods"])
    assertEquals(listOf("Authorization, Content-Type"), headers["access-control-allow-headers"])
  }

  @Test fun anEndpointsOwnVaryIsKept() = withServer({
    FleetHttpServer.Response.json(200, "{}", mapOf("Vary" to "Accept-Encoding"))
  }) { port ->
    assertEquals(setOf("Accept-Encoding", "Origin"),
        exchange(port, phonePage).second.getValue("vary").flatMap { it.split(", ") }.toSet())
  }

  private fun millisUntilClosed(port: Int, trickle: Boolean): Long = Socket("127.0.0.1", port).use { socket ->
    val started = System.nanoTime()
    fun elapsed() = (System.nanoTime() - started) / 1_000_000
    val out = socket.getOutputStream()
    out.write("GET /info HTTP/1.1\r\nX-Slow: ".toByteArray())
    socket.soTimeout = 500
    while (elapsed() < 20_000) {
      if (trickle && runCatching { out.write('x'.code) }.isFailure) break
      try { if (socket.getInputStream().read() == -1) break }
      catch (_: java.net.SocketTimeoutException) { continue }
      catch (_: java.io.IOException) { break }
    }
    elapsed()
  }

  @Test fun aStalledHeadReleasesItsThreadWithinSeconds() = withServer { port ->
    val held = millisUntilClosed(port, trickle = false)
    assertTrue("held $held ms", held in 3_000..7_500)
  }

  @Test fun aTrickledHeadReleasesItsThreadWithinSeconds() = withServer { port ->
    val held = millisUntilClosed(port, trickle = true)
    assertTrue("held $held ms", held in 3_000..7_500)
  }
}
