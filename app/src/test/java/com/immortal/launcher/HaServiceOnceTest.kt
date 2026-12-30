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
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`

/** A connection that drops after the command arrived, played by a server on this machine. */
class HaServiceOnceTest {
  private val arrived = CopyOnWriteArrayList<String>()

  /** Answers the first request on each connection and hangs up on the next one, as a restarting server does. */
  private fun serve(socket: Socket) {
    val input: BufferedReader = socket.getInputStream().bufferedReader()
    repeat(2) { turn ->
      val path = (input.readLine() ?: return).split(' ')[1]
      var length = 0
      while (true) {
        val header = input.readLine() ?: return
        if (header.isEmpty()) break
        if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
      }
      repeat(length) { input.read() }
      arrived += path.removePrefix("/api/services/")
      if (turn == 1) return
      socket.getOutputStream().run { write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n[]".toByteArray()); flush() }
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

  @Test fun `an unlock that got no reply arrives once`() {
    ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
      thread(isDaemon = true) {
        try {
          while (true) server.accept().let { s -> thread(isDaemon = true) { try { s.use(::serve) } catch (_: IOException) { } } }
        } catch (_: IOException) {
          // closed
        }
      }
      val context = context(server.localPort)
      mockStatic(Log::class.java).use {
        assertTrue(HaClient.callService(context, "light", "turn_on", "light.a", once = true))
        assertFalse(HaClient.callService(context, "lock", "unlock", "lock.front", once = true))
      }
      assertEquals(listOf("light/turn_on", "lock/unlock"), arrived.toList())
    }
  }
}
