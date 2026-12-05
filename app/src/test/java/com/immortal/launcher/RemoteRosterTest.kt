/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure roster sanitiser behind the server-synced backup (no Context / prefs needed). */
class RemoteRosterTest {

  private fun entry(name: String?, base: String?, token: String?): String {
    val sb = StringBuilder("{")
    val parts = mutableListOf<String>()
    if (name != null) parts += "\"name\":\"$name\""
    if (base != null) parts += "\"base\":\"$base\""
    if (token != null) parts += "\"token\":\"$token\""
    sb.append(parts.joinToString(",")).append("}")
    return sb.toString()
  }

  @Test
  fun keepsWellFormedEntries() {
    val raw = "[${entry("Kitchen", "http://10.0.0.5:8723", "tok1")}]"
    val out = RemoteRoster.sanitize(raw)
    assertEquals(1, out.length())
    val o = out.getJSONObject(0)
    assertEquals("Kitchen", o.getString("name"))
    assertEquals("http://10.0.0.5:8723", o.getString("base"))
    assertEquals("tok1", o.getString("token"))
  }

  @Test
  fun dropsEntriesMissingBaseOrToken() {
    val raw =
        "[" +
            entry("A", "http://192.168.1.11:8723", "tok") + "," +
            entry("B", null, "tok") + "," + // no base
            entry("C", "http://192.168.1.13:8723", null) + // no token
            "]"
    val out = RemoteRoster.sanitize(raw)
    assertEquals(1, out.length())
    assertEquals("http://192.168.1.11:8723", out.getJSONObject(0).getString("base"))
  }

  @Test
  fun dedupesByBaseFirstWins() {
    val raw =
        "[" + entry("First", "http://192.168.1.24:8723", "tokA") + "," + entry("Second", "http://192.168.1.24:8723", "tokB") + "]"
    val out = RemoteRoster.sanitize(raw)
    assertEquals(1, out.length())
    assertEquals("tokA", out.getJSONObject(0).getString("token"))
  }

  @Test
  fun defaultsBlankName() {
    val raw = "[${entry("", "http://192.168.1.24:8723", "tok")}]"
    assertEquals("Portal", RemoteRoster.sanitize(raw).getJSONObject(0).getString("name"))
  }

  @Test
  fun garbageAndNonArrayBecomeEmpty() {
    assertEquals(0, RemoteRoster.sanitize(null).length())
    assertEquals(0, RemoteRoster.sanitize("").length())
    assertEquals(0, RemoteRoster.sanitize("not json").length())
    assertEquals(0, RemoteRoster.sanitize("{\"base\":\"x\"}").length()) // object, not array
  }

  @Test
  fun capsEntryCount() {
    val many = JSONArray()
    for (i in 0 until RemoteRoster.MAX_ENTRIES + 25) {
      many.put(org.json.JSONObject().put("name", "P$i").put("base", "http://192.168.2.$i:8723").put("token", "t$i"))
    }
    assertEquals(RemoteRoster.MAX_ENTRIES, RemoteRoster.sanitize(many.toString()).length())
  }

  @Test
  fun keepsOnlyPortalsOnTheHomeNetwork() {
    assertTrue(RemoteRoster.isHouseholdBase("http://192.168.1.20:8723"))
    assertTrue(RemoteRoster.isHouseholdBase("http://10.0.0.5:8723"))
    assertTrue(RemoteRoster.isHouseholdBase("http://172.20.1.9:8723"))
    assertTrue(RemoteRoster.isHouseholdBase("http://family-area.local:8723"))
    assertTrue(RemoteRoster.isHouseholdBase("http://100.101.7.3:8723"))
    assertTrue(RemoteRoster.isHouseholdBase("http://family.tail1234.ts.net:8723"))
    assertFalse(RemoteRoster.isHouseholdBase("http://evil.example:8723"))
    assertFalse(RemoteRoster.isHouseholdBase("http://8.8.8.8:8723"))
    assertFalse(RemoteRoster.isHouseholdBase("http://172.32.0.1:8723"))
    assertFalse(RemoteRoster.isHouseholdBase("http://user@192.168.1.20:8723"))
    assertFalse(RemoteRoster.isHouseholdBase("file:///sdcard/x"))
    assertFalse(RemoteRoster.isHouseholdBase("http://192.168.1.020:8723"))
  }
}
