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
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** The card's real requests against a small made-up Home Assistant on this machine, on a made-up clock. */
class HaCardServerTest {
  private val lamp = "light.example"
  private val script = "script.example"

  private class House : AutoCloseable {
    val posts = CopyOnWriteArrayList<String>()
    val states = ConcurrentHashMap<String, String>()
    @Volatile var now = 0L
    /** How long a device takes to report what it was told. */
    @Volatile var lag = 0L
    /** The request is carried out, but the answer is a gateway's time-out. */
    @Volatile var loseReplies = false
    private val due = CopyOnWriteArrayList<Triple<Long, String, String>>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val url get() = "http://127.0.0.1:${server.address.port}"

    init {
      server.createContext("/") { exchange -> exchange.use { handle(it) } }
      server.start()
    }

    fun later(at: Long, id: String, state: String) { due += Triple(at, id, state) }

    private fun handle(exchange: HttpExchange) {
      due.filter { it.first <= now }.forEach { states[it.second] = it.third; due.remove(it) }
      val path = exchange.requestURI.path
      if (exchange.requestMethod == "GET") {
        val id = path.substringAfterLast('/')
        return exchange.reply(200, JSONObject().put("entity_id", id).put("state", states.getValue(id)).toString())
      }
      val id = JSONObject(exchange.requestBody.readBytes().toString(Charsets.UTF_8)).getString("entity_id")
      posts += path.removePrefix("/api/services/")
      val next = when (path.substringAfterLast('/')) {
        "turn_on" -> "on"
        "turn_off" -> "off"
        else -> if (states[id] == "on") "off" else "on"
      }
      if (lag == 0L) states[id] = next else later(now + lag, id, next)
      exchange.reply(if (loseReplies) 504 else 200, "[]")
    }

    private fun HttpExchange.reply(code: Int, text: String) {
      val bytes = text.toByteArray()
      sendResponseHeaders(code, bytes.size.toLong())
      responseBody.write(bytes)
    }

    private fun HttpExchange.use(block: (HttpExchange) -> Unit) = try { block(this) } finally { close() }

    override fun close() = server.stop(0)
  }

  private fun context(url: String): Context {
    val prefs = mock(SharedPreferences::class.java)
    `when`(prefs.getString("base_url", "")).thenReturn(url)
    `when`(prefs.getString("token", "")).thenReturn("example")
    val context = mock(Context::class.java)
    `when`(context.getSharedPreferences("immortal_ha", Context.MODE_PRIVATE)).thenReturn(prefs)
    return context
  }

  /** What the tile said at every pause goes into the list. Requests stay on this thread, where Log is replaced. */
  private fun onCard(id: String, state: String,
      block: suspend CoroutineScope.(House, HaTileRunner, List<String>) -> Unit) {
    House().use { house ->
      house.states[id] = state
      Mockito.mockStatic(Log::class.java).use {
        runBlocking {
          val said = mutableListOf<String>()
          lateinit var tiles: HaTileRunner
          tiles = HaTileRunner(0, HaCardLink(context(house.url), EmptyCoroutineContext),
              pause = { said += tiles.truth.view(id).status; house.now += it })
          tiles.readAll(listOf(id))
          block(house, tiles, said)
        }
      }
    }
  }

  private fun HaTileRunner.says(id: String) = truth.view(id).status

  @Test
  fun `a lost reply sends nothing twice and the lamp stays on`() = onCard(lamp, "off") { house, tiles, _ ->
    house.loseReplies = true
    tiles.tap(lamp)
    assertEquals(listOf("light/turn_on"), house.posts)
    assertEquals("on", house.states[lamp])
    assertEquals("On", tiles.says(lamp))
  }

  @Test
  fun `an unread lamp gets one toggle, also when the reply is lost`() = onCard(lamp, "unavailable") { house, tiles, _ ->
    house.loseReplies = true
    tiles.tap(lamp)
    assertEquals(listOf("light/toggle"), house.posts)
    assertEquals("On", tiles.says(lamp))
  }

  @Test
  fun `a lock and a cover get one request when the reply is lost`() {
    for (id in listOf("lock.example", "cover.example")) onCard(id, "closed") { house, tiles, _ ->
      house.loseReplies = true
      tiles.tap(id)
      assertEquals(listOf(id.substringBefore('.') + "/toggle"), house.posts)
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
    assertEquals("Didn't switch", said.last())
    assertEquals("On", tiles.says(lamp))
  }

  @Test
  fun `a second tap asks for off even while the lamp still reports the old state`() =
      onCard(lamp, "off") { house, _, _ ->
        house.lag = 3_000
        var second = false
        lateinit var tiles: HaTileRunner
        tiles = HaTileRunner(0, HaCardLink(context(house.url), EmptyCoroutineContext), pause = {
          house.now += it
          if (!second) { second = true; tiles.tap(lamp) }
        })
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
}
