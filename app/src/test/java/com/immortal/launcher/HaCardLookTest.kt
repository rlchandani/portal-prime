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
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`

/** How Home's card reads what is in a scene before it runs it, against a made-up server on this machine. */
class HaCardLookTest {
  private val blinds = List(10) { "cover.blind_$it" }
  private val asked = CopyOnWriteArrayList<String>()
  private val templates = CopyOnWriteArrayList<String>()
  /** How many things came with each part of the answer. */
  private val parts = mutableListOf<Int>()

  private fun entity(id: String, cls: String = "blind", members: List<String>? = null) = JSONObject().put("entity_id", id).put("state", "open")
      .put("attributes", JSONObject().put("friendly_name", id.uppercase()).put("device_class", cls).putOpt("entity_id", members?.let(::JSONArray)))

  /** [template]: status and body of the answer to the one request. */
  private fun look(ids: List<String>, template: Pair<Int, String>): List<HaClient.EntityState> {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/api/") { ex ->
      val path = ex.requestURI.path
      asked += path
      val (code, body) = if (path == "/api/template") {
        templates += JSONObject(ex.requestBody.use { it.readBytes().toString(Charsets.UTF_8) }).getString("template")
        template
      } else 200 to entity(path.substringAfterLast('/')).toString()
      val bytes = body.toByteArray()
      ex.sendResponseHeaders(code, bytes.size.toLong())
      ex.responseBody.use { it.write(bytes) }
    }
    server.start()
    try {
      val found = mutableListOf<HaClient.EntityState>()
      mockStatic(Log::class.java).use {
        runBlocking { HaCardLink(context("http://127.0.0.1:${server.address.port}"), EmptyCoroutineContext).look(ids) { found += it; parts += it.size } }
      }
      return found
    } finally {
      server.stop(0)
    }
  }

  private fun context(url: String): Context {
    val prefs = mock(SharedPreferences::class.java)
    `when`(prefs.getString("base_url", "")).thenReturn(url)
    `when`(prefs.getString("token", "")).thenReturn("example")
    return mock(Context::class.java).also { `when`(it.getSharedPreferences("immortal_ha", Context.MODE_PRIVATE)).thenReturn(prefs) }
  }

  @Test fun `ten members cost one request, and a group's own come with it`() {
    val answer = JSONObject().put("members", JSONArray(blinds.map { entity(it) } + entity("cover.inner", members = listOf("cover.door")) +
        entity("cover.door", "door"))).toString()
    val found = look(blinds + "cover.inner", 200 to answer)
    assertEquals(listOf("/api/template"), asked)
    assertEquals(blinds + "cover.inner" + "cover.door", found.map { it.entityId })
    assertEquals(listOf("cover.door"), found.first { it.entityId == "cover.inner" }.members)
    assertEquals("door", found.last().deviceClass)
    blinds.forEach { assertTrue(it, "\"$it\"" in templates.single()) }
    assertFalse("the list starts a statement, not an expression", "{{%" in templates.single())
  }

  @Test fun `where the one request is refused each is read by itself`() {
    for (code in listOf(400, 401)) {
      asked.clear()
      parts.clear()
      assertEquals(blinds, look(blinds, code to "{}").map { it.entityId })
      assertEquals(listOf("/api/template") + blinds.map { "/api/states/$it" }.toSet().sorted(), asked.take(1) + asked.drop(1).sorted())
      assertEquals("each counts as soon as it is there", List(10) { 1 }, parts)
    }
  }

  @Test fun `only an id is ever written into the template`() {
    val odd = "cover.x\"] %}{{ states }}"
    look(listOf(odd, "cover.a"), 200 to """{"members":[]}""")
    assertFalse("states }}" in templates.single().substringBefore("%}"))
    assertTrue("""next=["cover.a"]""" in templates.single())
  }
}
