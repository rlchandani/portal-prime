/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.io.BufferedReader
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`

/** One attempt, and what became of it, against a server on this machine. */
class HaServiceOnceTest {
  private val arrived = CopyOnWriteArrayList<String>()
  /** Whether that command came over a connection that had served a request before. */
  private val reused = CopyOnWriteArrayList<Boolean>()
  /** The status every command is answered with; null hangs up without a reply. */
  @Volatile private var status: Int? = null

  private fun serve(socket: Socket) {
    val input: BufferedReader = socket.getInputStream().bufferedReader()
    var served = 0
    while (true) {
      val (method, path) = (input.readLine() ?: return).split(' ')
      var length = 0
      while (true) {
        val header = input.readLine() ?: return
        if (header.isEmpty()) break
        if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
      }
      repeat(length) { input.read() }
      var code = 200
      if (method == "POST") {
        arrived += path.removePrefix("/api/services/")
        reused += served > 0
        code = status ?: return
      }
      socket.getOutputStream().run { write("HTTP/1.1 $code X\r\nContent-Length: 2\r\n\r\n[]".toByteArray()); flush() }
      served++
    }
  }

  private fun context(port: Int): Context {
    val prefs = mock(SharedPreferences::class.java)
    `when`(prefs.getString(anyString(), anyString())).thenAnswer {
      when (it.getArgument<String>(0)) {
        "base_url" -> "http://127.0.0.1:$port"
        "token" -> "test"
        else -> it.getArgument<String>(1)
      }
    }
    return mock(Context::class.java).also { `when`(it.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs) }
  }

  private fun serving(block: (Int) -> Unit) = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
    thread(isDaemon = true) {
      try {
        while (true) server.accept().let { s -> thread(isDaemon = true) { try { s.use(::serve) } catch (_: IOException) { } } }
      } catch (_: IOException) {
        // closed
      }
    }
    mockStatic(Log::class.java).use { block(server.localPort) }
  }

  @Test fun `an unlock whose reply is lost arrives once and is not called refused`() = serving { port ->
    URL("http://127.0.0.1:$port/api/").openStream().use { it.readBytes() } // leaves its connection open for the next
    assertEquals(HaReply.LOST, HaClient.callOnce(context(port), "lock", "unlock", "lock.front"))
    assertEquals(listOf("lock/unlock"), arrived.toList())
    assertEquals("must go over the open connection", listOf(true), reused.toList())
  }

  @Test fun `done, refused and lost are told apart`() = serving { port ->
    val context = context(port)
    for ((code, reply) in listOf(200 to HaReply.DONE, 400 to HaReply.REFUSED,
        302 to HaReply.REFUSED, 504 to HaReply.LOST)) {
      status = code
      assertEquals("$code", reply, HaClient.callOnce(context, "cover", "open_cover", "cover.big_door"))
    }
  }
}
