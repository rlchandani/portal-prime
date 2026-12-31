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
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`

/** An older Home Assistant that rejects the full template, played by a server on this machine. */
class HaDashboardFallbackTest {
  private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
  private val scenes = """{"scenes":[{"id":"scene.movie","name":"Movie","entity_id":["light.a"]},{"id":"scene.dinner","name":"Dinner"}]}"""

  /** The house [HaDashboardApi.fetchHouse] gives when the full template is answered by [house] and the scene request by [sceneAnswer] (code, body). */
  private fun fetch(house: Pair<Int, String> = 400 to """{"message":"bad template"}""", sceneAnswer: () -> Pair<Int, String>): HaResult<HaDashboardApi.House> {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/api/") { ex ->
      val asked = ex.requestBody.use { it.readBytes().toString(Charsets.UTF_8) }
      val template = if (asked.isBlank()) "" else JSONObject(asked).getString("template")
      if (template.isNotEmpty()) this.asked += template
      val (code, body) = when {
        template.isEmpty() -> 200 to """{"entity_id":"light.a","state":"on","attributes":{"friendly_name":"Lamp"}}"""
        "areas()" in template && "states.scene" in template -> house
        "areas()" in template -> 200 to """[{"id":"den","name":"Den","entities":["light.a"]}]"""
        else -> sceneAnswer()
      }
      val bytes = body.toByteArray(Charsets.UTF_8)
      try {
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
      } catch (_: java.io.IOException) {
        // The app stopped waiting.
      } finally {
        ex.close()
      }
    }
    server.start()
    try {
      return mockStatic(Log::class.java).use { HaDashboardApi.fetchHouse(context(server.address.port)) }
    } finally {
      server.stop(0)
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

  private fun assertRooms(result: HaResult<HaDashboardApi.House>, sceneNames: List<String>) {
    val house = (result as HaResult.Ok).value
    assertEquals(listOf("Den"), house.areas.map { it.name })
    assertEquals(listOf("light.a"), house.areas.single().details.map { it.entityId })
    assertEquals(sceneNames, house.scenes.map { it.name })
  }

  @Test fun `the fallback asks for the scenes too`() = assertRooms(fetch { 200 to scenes }, listOf("Movie", "Dinner"))

  @Test fun `both requests ask what a scene changes`() {
    val house = (fetch { 200 to scenes } as HaResult.Ok).value
    assertEquals(listOf(listOf("light.a"), null), house.scenes.map { it.members })
    val withScenes = asked.filter { "states.scene" in it }
    assertEquals(2, withScenes.size)
    assertEquals("a group's members, in the same request", 1, asked.count { """state_attr(e,"entity_id")""" in it })
    withScenes.forEach { assertEquals(it, true, """state_attr(s.entity_id,"entity_id")""" in it) }
    // Not every type can be written as JSON; one odd scene must not cost the page its answer.
    withScenes.forEach { assertEquals(it, true, "m is not string" in it && "m | list | tojson" in it) }
  }

  @Test fun `what is inside a group comes with the rooms, in the one request`() {
    val body = """{"areas":[{"id":"den","name":"Den","entities":[{"entity_id":"cover.all","state":"open","attributes":{"friendly_name":"All","entity_id":["cover.x7"]}}]}],
      "scenes":[],"members":[{"entity_id":"cover.x7","state":"open","attributes":{"friendly_name":"Shade","device_class":"shade"}}]}"""
    val house = (fetch(house = 200 to body) { 500 to "" } as HaResult.Ok).value
    assertEquals(1, asked.size)
    assertEquals(true, """"members":[""" in asked.single())
    val tap = HaDashboardSession.Action.Tap(house.areas.single().details.single())
    assertEquals(HaDashboardGuard.Verdict.Send(tap), HaDashboardGuard.decide(tap, house, HaDashboardGuard.Rules(ControlCenterConfig.Settings())))
  }

  @Test fun `a refused or unreadable scene request leaves the rooms`() {
    assertRooms(fetch { 400 to "{}" }, emptyList())
    assertRooms(fetch { 500 to scenes }, emptyList())
    assertRooms(fetch { 200 to "not json" }, emptyList())
  }

  @Test fun `a slow scene request is given up, the rooms stay`() {
    // Longer than the app's two seconds; an app that waited would get the scenes.
    assertRooms(fetch { Thread.sleep(3_500); 200 to scenes }, emptyList())
  }
}
