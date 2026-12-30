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
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** The card's real requests against a small made-up Home Assistant on this machine, on a made-up clock. */
class HaCardServerTest {
  private val lamp = "light.example"
  private val script = "script.example"

  /** What happens to a tap after it was carried out ([REFUSE]: it was not). */
  private enum class Answer { OK, REFUSE, GATEWAY_TIMEOUT, DROP, SILENCE }

  /** Raw sockets, because a ready-made server can't drop a kept-alive connection in the middle of a request. */
  private class House : AutoCloseable {
    /** Every POST that arrived, also one the platform sent again by itself. */
    val posts = CopyOnWriteArrayList<String>()
    /** Whether that POST came over a connection that had served a request before. */
    val reused = CopyOnWriteArrayList<Boolean>()
    val states = ConcurrentHashMap<String, String>()
    @Volatile var now = 0L
    /** How long a device takes to report what it was told. */
    @Volatile var lag = 0L
    @Volatile var answer = Answer.OK
    private val due = CopyOnWriteArrayList<Triple<Long, String, String>>()
    private val open = CopyOnWriteArrayList<Socket>()
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val url = "http://127.0.0.1:${server.localPort}"

    init {
      thread(isDaemon = true) {
        try {
          while (true) {
            val socket = server.accept()
            open += socket
            thread(isDaemon = true) { try { socket.use { serve(it) } } catch (_: IOException) { } }
          }
        } catch (_: IOException) {
          // closed
        }
      }
    }

    fun later(at: Long, id: String, state: String) { due += Triple(at, id, state) }

    private fun serve(socket: Socket) {
      val input = BufferedInputStream(socket.getInputStream())
      var served = 0
      while (true) {
        val first = line(input) ?: return
        var length = 0
        while (true) {
          val header = line(input) ?: return
          if (header.isEmpty()) break
          if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
        }
        val body = ByteArray(length)
        var filled = 0
        while (filled < length) {
          val count = input.read(body, filled, length - filled)
          if (count < 0) return
          filled += count
        }
        val (method, path) = first.split(' ')
        val reply = if (method == "GET") 200 to read(path.substringAfterLast('/'))
            else post(path, String(body, Charsets.UTF_8), served > 0) ?: return
        val bytes = reply.second.toByteArray()
        socket.getOutputStream().run {
          write("HTTP/1.1 ${reply.first} X\r\nContent-Length: ${bytes.size}\r\n\r\n".toByteArray())
          write(bytes)
          flush()
        }
        served++
      }
    }

    private fun line(input: InputStream): String? {
      val text = StringBuilder()
      while (true) {
        val next = input.read()
        if (next < 0) return null
        if (next == '\n'.code) return text.toString().trimEnd('\r')
        text.append(next.toChar())
      }
    }

    private fun read(id: String): String {
      due.filter { it.first <= now }.forEach { states[it.second] = it.third; due.remove(it) }
      return JSONObject().put("entity_id", id).put("state", states.getValue(id)).toString()
    }

    /** Null: hang up without a reply. */
    private fun post(path: String, body: String, reusedConnection: Boolean): Pair<Int, String>? {
      posts += path.removePrefix("/api/services/")
      reused += reusedConnection
      if (answer == Answer.REFUSE) return 400 to "[]"
      val id = JSONObject(body).getString("entity_id")
      val next = when (path.substringAfterLast('/')) {
        "turn_on" -> "on"
        "turn_off" -> "off"
        else -> if (states[id] == "on") "off" else "on"
      }
      if (lag == 0L) states[id] = next else later(now + lag, id, next)
      return when (answer) {
        Answer.GATEWAY_TIMEOUT -> 504 to "[]"
        Answer.DROP -> null
        Answer.SILENCE -> { Thread.sleep(SILENCE_MS); null }
        else -> 200 to "[]"
      }
    }

    override fun close() {
      server.close()
      open.forEach { runCatching { it.close() } }
    }
  }

  /** Writes down what the tile says at every point where the screen could be drawn. */
  private class Watched(private val link: HaTileLink, private val note: () -> Unit) : HaTileLink {
    override suspend fun read(ids: List<String>): List<HaClient.EntityState> { note(); return link.read(ids) }
    override suspend fun runScene(id: String): HaReply { note(); return link.runScene(id) }
    override suspend fun turn(id: String, on: Boolean): HaReply { note(); return link.turn(id, on) }
    override suspend fun toggle(id: String): HaReply { note(); return link.toggle(id) }
    override suspend fun move(id: String, to: HaAim): HaReply { note(); return link.move(id, to) }
  }

  private fun context(url: String): Context {
    val prefs = mock(SharedPreferences::class.java)
    `when`(prefs.getString("base_url", "")).thenReturn(url)
    `when`(prefs.getString("token", "")).thenReturn("example")
    val context = mock(Context::class.java)
    `when`(context.getSharedPreferences("immortal_ha", Context.MODE_PRIVATE)).thenReturn(prefs)
    return context
  }

  /** Everything the tile says after the first read goes into the list. Requests stay on this thread, where Log is replaced. */
  private fun onCard(id: String, state: String,
      block: suspend CoroutineScope.(House, HaTileRunner, MutableList<String>) -> Unit) {
    House().use { house ->
      house.states[id] = state
      Mockito.mockStatic(Log::class.java).use {
        runBlocking {
          val said = mutableListOf<String>()
          lateinit var tiles: HaTileRunner
          val note = { said += tiles.truth.view(id).status }
          tiles = HaTileRunner(0, Watched(link(house), note), pause = { note(); house.now += it }, time = { house.now })
          tiles.readAll(listOf(id))
          said.clear()
          block(house, tiles, said)
        }
      }
    }
  }

  private fun link(house: House) =
      HaCardLink(context(house.url), EmptyCoroutineContext, replyTimeoutMs = REPLY_TIMEOUT_MS)

  private fun HaTileRunner.says(id: String) = truth.view(id).status

  @Test
  fun `a lost reply sends nothing twice and the lamp goes from On to Sending to On`() {
    for (lost in listOf(Answer.GATEWAY_TIMEOUT, Answer.DROP, Answer.SILENCE)) onCard(lamp, "off") { house, tiles, said ->
      house.answer = lost
      house.lag = 3_000
      tiles.tap(lamp)
      assertEquals("$lost", listOf("light/turn_on"), house.posts)
      assertEquals("$lost", listOf("On", "Sending…"), said.distinct())
      assertEquals("$lost", "On", tiles.says(lamp))
    }
  }

  /** Here the platform sends a buffered body a second time by itself. */
  @Test
  fun `a kept-alive connection that drops does not repeat the tap`() {
    for (id in listOf("cover.example", "scene.example", script, lamp)) onCard(id, "unavailable") { house, tiles, _ ->
      house.answer = Answer.DROP
      URL("${house.url}/api/states/$id").openStream().use { it.readBytes() } // leaves its connection open for the next
      tiles.tap(id)
      assertEquals(id, 1, house.posts.size)
      assertTrue("$id must go over the open connection", house.reused.single())
    }
  }

  @Test
  fun `a door that was asked about gets the one service it was asked for, also when the reply is lost`() =
      onCard("cover.example", "closed") { house, tiles, said ->
        house.answer = Answer.DROP
        house.lag = 60_000
        tiles.tap("cover.example", to = HaAim.ON)
        assertEquals(listOf("cover/open_cover"), house.posts)
        assertTrue("$said", "No answer" in said)
      }

  @Test
  fun `a moving door is stopped, closed by name`() = onCard("cover.example", "opening") { house, tiles, _ ->
    tiles.tap("cover.example", to = HaAim.STOP)
    tiles.tap("cover.example", to = HaAim.OFF)
    assertEquals(listOf("cover/stop_cover", "cover/close_cover"), house.posts)
  }

  @Test
  fun `a valve is closed by its own service`() = onCard("valve.example", "open") { house, tiles, _ ->
    tiles.tap("valve.example", to = HaAim.OFF)
    assertEquals(listOf("valve/close_valve"), house.posts)
  }

  @Test
  fun `an unread lamp gets one toggle, also when the reply is lost`() = onCard(lamp, "unavailable") { house, tiles, _ ->
    house.answer = Answer.DROP
    tiles.tap(lamp)
    assertEquals(listOf("light/toggle"), house.posts)
    assertEquals("On", tiles.says(lamp))
  }

  @Test
  fun `a refusal is said at once`() = onCard(lamp, "off") { house, tiles, said ->
    house.answer = Answer.REFUSE
    tiles.tap(lamp)
    assertEquals(listOf("On", "Didn't switch", "Off"), said)
    assertEquals(HaTileRunner.NOTE_MS, house.now)
    assertEquals(1, house.posts.size)
  }

  @Test
  fun `nobody there is said soon, without claiming more`() = onCard(lamp, "off") { house, tiles, said ->
    house.close()
    tiles.tap(lamp)
    assertEquals(listOf("On", "No answer", "Off"), said.distinct())
    assertTrue(house.now <= 1_000 + HaTileRunner.NOTE_MS)
    assertEquals("Off", tiles.says(lamp))
  }

  @Test
  fun `a cover gets one request when the reply is lost, a lock none`() {
    for ((id, expected) in listOf("cover.example" to listOf("cover/toggle"), "lock.example" to emptyList<String>())) {
      onCard(id, "closed") { house, tiles, _ ->
        house.answer = Answer.DROP
        tiles.tap(id)
        assertEquals(expected, house.posts)
      }
    }
  }

  @Test
  fun `a lamp that takes twelve seconds is never called a failure`() = onCard(lamp, "off") { house, tiles, said ->
    house.lag = 12_000
    tiles.tap(lamp)
    assertEquals(setOf("On"), said.toSet())
    assertEquals("On", tiles.says(lamp))
  }

  @Test
  fun `a lamp that switches while the note is up is seen when it ends`() = onCard(lamp, "off") { house, tiles, said ->
    house.lag = 18_000
    tiles.tap(lamp)
    assertEquals(listOf("On", "Didn't switch", "Off"), said.distinct())
    assertEquals("On", tiles.says(lamp))
  }

  @Test
  fun `a second tap asks for off even while the lamp still reports the old state`() =
      onCard(lamp, "off") { house, _, _ ->
        house.lag = 3_000
        var second = false
        lateinit var tiles: HaTileRunner
        tiles = HaTileRunner(0, link(house), pause = {
          house.now += it
          if (!second) { second = true; tiles.tap(lamp) }
        }, time = { house.now })
        tiles.readAll(listOf(lamp))
        tiles.tap(lamp)
        assertEquals(listOf("light/turn_on", "light/turn_off"), house.posts)
        assertEquals("Off", tiles.says(lamp))
      }

  @Test
  fun `losing power after a tap is a dash, not a failure`() = onCard(lamp, "off") { house, tiles, said ->
    house.lag = 60_000
    house.later(1_000, lamp, "unavailable")
    tiles.tap(lamp)
    assertFalse("Didn't switch" in said)
    assertEquals("—", tiles.says(lamp))
  }

  @Test
  fun `a short script does not stay on`() = onCard(script, "off") { house, tiles, _ ->
    house.later(2_000, script, "off")
    tiles.tap(script)
    assertEquals(listOf("script/turn_on"), house.posts)
    assertEquals("Off", tiles.says(script))
  }

  private companion object {
    const val REPLY_TIMEOUT_MS = 2_000
    /** Longer than the card waits. */
    const val SILENCE_MS = 5_000L
  }
}
