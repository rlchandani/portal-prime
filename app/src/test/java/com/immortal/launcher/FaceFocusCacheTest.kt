/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FaceFocusCacheTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test fun `malformed seven field entry can be repaired only by a valid region result`() {
    val file = temporary.root.resolve("face_focus.json")
    file.writeText("""{"bad":"0.2,0.3,0.8,NaN,0.2,0.4,0.5"}""")
    val cache = FaceFocusCache(file)
    assertTrue(cache.needsAnalysis("bad"))
    assertFalse(cache.record("bad", "0.5,0.5,0.9"))
    assertTrue("Stale point work suppressed region repair", cache.needsAnalysis("bad"))
    val repaired = "0.4,0.6,0.9,0.1,0.2,0.8,0.9"
    assertTrue(cache.record("bad", repaired))
    cache.persist()
    assertFalse(cache.needsAnalysis("bad"))
    assertFalse(cache.record("bad", "0.1,0.1,0.2,NaN,0.0,0.5,0.5"))
    assertEquals(repaired, JSONObject(file.readText()).getString("bad"))
  }

  @Test fun `legacy no-face reanalysis is bounded without replacing the old point`() {
    val file = temporary.root.resolve("face_focus.json")
    file.writeText("""{"old":"0.2,0.3,0.8"}""")
    val first = FaceFocusCache(file)
    val peer = FaceFocusCache(file)
    assertTrue(first.needsAnalysis("old"))
    assertFalse(first.record("old", ""))
    assertFalse(peer.needsAnalysis("old"))
    first.persist()
    assertEquals("0.2,0.3,0.8", JSONObject(file.readText()).getString("old"))
    assertFalse(peer.record("old", "0.5,0.5,0.9"))
    // A valid result already in flight can still upgrade the preserved legacy metadata.
    assertTrue(peer.record("old", "0.4,0.6,0.9,0.1,0.2,0.8,0.9"))
    assertFalse(first.record("old", ""))
  }

  @Test fun `weighted legacy entries need bounds while empty and seven fields are final`() {
    val file = temporary.root.resolve("face_focus.json")
    file.writeText("""{"old":"0.2,0.3,0.8","empty":"","complete":"0.2,0.3,0.8,0.1,0.2,0.4,0.5"}""")
    val cache = FaceFocusCache(file)
    assertTrue(cache.needsAnalysis("old"))
    assertFalse(cache.needsAnalysis("empty"))
    assertFalse(cache.needsAnalysis("complete"))
  }

  @Test fun `valid bounds upgrade legacy weight and late point or region cannot overwrite winner`() {
    val file = temporary.root.resolve("face_focus.json")
    file.writeText("""{"old":"0.2,0.3,0.8"}""")
    val earlier = FaceFocusCache(file)
    val peer = FaceFocusCache(file)
    assertEquals("0.2,0.3,0.8", earlier.entry("old"))
    val upgraded = "0.4,0.6,0.9,0.1,0.2,0.8,0.9"
    assertTrue(peer.record("old", upgraded))
    peer.persist()
    assertFalse(earlier.record("old", "0.1,0.1,0.2"))
    assertFalse(earlier.record("old", "0.1,0.1,0.2,0.0,0.0,0.5,0.5"))
    earlier.persist()
    assertEquals(upgraded, earlier.entry("old"))
    assertEquals(upgraded, JSONObject(file.readText()).getString("old"))
    assertFalse(peer.needsAnalysis("old"))
  }

  @Test fun `legacy weighted result survives no-face and invalid region upgrades`() {
    val file = temporary.root.resolve("face_focus.json")
    file.writeText("""{"old":"0.2,0.3,0.8"}""")
    val cache = FaceFocusCache(file)
    for (incoming in listOf("", "0.5,0.5,0.9", "0.5,0.5,0.9,NaN,0.1,0.8,0.9",
        "0.5,0.5,0.9,0.8,0.1,0.2,0.9", "0.5,0.5,0.9,-0.1,0.1,0.8,0.9")) {
      assertFalse(cache.record("old", incoming))
    }
    cache.persist()
    assertEquals("0.2,0.3,0.8", JSONObject(file.readText()).getString("old"))
  }

  @Test fun `valid region cannot upgrade legacy metadata with invalid point or weight fields`() {
    val file = temporary.root.resolve("face_focus.json")
    file.writeText("""{"old":"0.2,0.3,0.8"}""")
    val cache = FaceFocusCache(file)
    for (prefix in listOf("bad,0.5,0.9", "NaN,0.5,0.9", "0.5,Infinity,0.9",
        "0.5,0.5,NaN", "-0.1,0.5,0.9", "0.5,0.5,1.1")) {
      assertFalse(cache.record("old", "$prefix,0.1,0.1,0.8,0.9"))
    }
    assertEquals("0.2,0.3,0.8", cache.entry("old"))
  }

  @Test fun `earlier hydrated cache cannot overwrite newer results for the same URL`() {
    val file = temporary.root.resolve("face_focus.json")
    file.writeText("""{"old":"0.2,0.3","no-face":""}""")
    val earlier = FaceFocusCache(file)
    val later = FaceFocusCache(file)
    assertEquals("0.2,0.3", earlier.entry("old"))
    assertTrue(later.record("old", "0.4,0.6,0.8"))
    later.persist()
    assertFalse(earlier.record("old", "0.1,0.1,0.2"))
    assertFalse(earlier.record("no-face", "0.1,0.1,0.2"))
    earlier.persist()
    assertEquals("0.4,0.6,0.8", earlier.entry("old"))
    val disk = JSONObject(file.readText())
    assertEquals("0.4,0.6,0.8", disk.getString("old"))
    assertEquals("", disk.getString("no-face"))
  }

  @Test fun `separate cache handles persist the latest merged snapshot`() {
    val file = temporary.root.resolve("face_focus.json")
    val first = FaceFocusCache(file)
    val second = FaceFocusCache(file)
    assertNull(first.entry("a"))
    assertNull(second.entry("b"))
    first.record("a", "0.2,0.3,0.8")
    second.record("b", "")
    second.persist()
    first.persist()
    val disk = JSONObject(file.readText())
    assertEquals("0.2,0.3,0.8", disk.getString("a"))
    assertEquals("", disk.getString("b"))
    assertEquals("0.2,0.3,0.8", second.entry("a"))
  }

  private val faces = "0.4,0.6,0.9,0.1,0.2,0.8,0.9"
  private fun icloud(photo: Int, signature: String) =
      "https://cvws-h2.icloud-content.com/B/${"checksum%032d".format(photo)}/IMG.JPG?o=$signature&e=1798000000"
  private fun google(photo: Int, size: String) = "https://lh3.googleusercontent.com/pw/${"token%032d".format(photo)}=$size"

  @Test fun `a shared photo keeps its result under every new link, and no link is stored`() {
    val file = temporary.root.resolve("face_focus.json")
    val cache = FaceFocusCache(file)
    assertTrue(cache.record(icloud(1, "first"), faces))
    assertTrue(cache.record(google(1, "w100"), ""))
    assertTrue(cache.record("https://photos.test/a.jpg?key=secret", ""))
    assertEquals(faces, cache.entry(icloud(1, "second")))
    assertFalse(cache.needsAnalysis(icloud(1, "second")))
    assertFalse(cache.needsAnalysis(google(1, "w2048-h1200")))
    assertTrue("another photo", cache.needsAnalysis(icloud(2, "first")))
    assertFalse(cache.needsAnalysis("https://photos.test/a.jpg?key=secret"))
    assertTrue(cache.isComplete(listOf(icloud(1, "third"), google(1, "w1"))))
    cache.persist()
    val stored = file.readText()
    for (part in listOf("http", "icloud", "google", "checksum", "token", "first", "secret")) assertFalse(part, part in stored)
    assertEquals(3, JSONObject(stored).length())
    val hash = java.security.MessageDigest.getInstance("SHA-256").digest("https://photos.test/a.jpg?key=secret".toByteArray())
    assertTrue(JSONObject(stored).has("photo:" + hash.take(16).joinToString("") { "%02x".format(it) }))
  }

  @Test fun `an old file of links becomes one entry for each photo when it is tidied`() {
    val file = temporary.root.resolve("face_focus.json")
    val old = JSONObject().put("file:///a.jpg", faces)
    for (i in 1..50) old.put(icloud(7, "s$i"), if (i == 20) faces else "")
    file.writeText(old.toString())
    temporary.root.resolve("face_focus.json.123.tmp").writeText(old.toString())
    FaceFocusStore.tidy(temporary.root)
    val disk = JSONObject(file.readText())
    assertEquals(2, disk.length())
    assertEquals(faces, disk.getString("file:///a.jpg"))
    assertFalse("http" in file.readText())
    assertEquals("the best of them", faces, FaceFocusCache(file).entry(icloud(7, "new")))
    assertEquals(listOf("face_focus.json"), temporary.root.list()!!.toList())
  }

  @Test fun `tidying leaves a good file alone and makes none`() {
    val file = temporary.root.resolve("face_focus.json")
    FaceFocusStore.tidy(temporary.root)
    assertFalse(file.exists())
    file.writeText("{ \"file:///a.jpg\" : \"\" }")
    FaceFocusStore.tidy(temporary.root)
    assertEquals("{ \"file:///a.jpg\" : \"\" }", file.readText())
  }

  @Test fun `a file far over the limit or not readable is started anew`() {
    for ((name, text) in listOf("large" to "{\"${icloud(1, "x")}\":\"${"0".repeat(9 * 1024 * 1024)}\"}", "cut" to "{\"${icloud(1, "x")}")) {
      val folder = temporary.newFolder(name)
      folder.resolve("face_focus.json").writeText(text)
      FaceFocusStore.tidy(folder)
      assertEquals(name, "{}", folder.resolve("face_focus.json").readText())
    }
  }

  @Test fun `the photos used longest ago go first once there are too many`() {
    val file = temporary.root.resolve("face_focus.json")
    val cache = FaceFocusCache(file)
    for (i in 0 until 6_000) cache.record(icloud(i, "a"), faces)
    assertFalse("photo 0 is used again", cache.needsAnalysis(icloud(0, "b")))
    cache.record(icloud(6_000, "a"), faces)
    assertNull(cache.entry(icloud(1, "b")))
    for (i in listOf(0, 2, 6_000)) assertEquals(faces, cache.entry(icloud(i, "b")))
    cache.persist()
    assertEquals(6_000, JSONObject(file.readText()).length())
    assertTrue("under a megabyte", file.length() < 1_000_000)
  }

  @Test fun `concurrent cache writers preserve updates from both handles`() {
    val file = temporary.root.resolve("face_focus.json")
    val first = FaceFocusCache(file)
    val second = FaceFocusCache(file)
    assertNull(first.entry("a0"))
    assertNull(second.entry("b0"))
    val start = java.util.concurrent.CountDownLatch(1)
    val writers = java.util.concurrent.Executors.newFixedThreadPool(2)
    try {
      val jobs = listOf(first to "a", second to "b").map { (cache, prefix) ->
        writers.submit {
          start.await()
          for (i in 0 until 16) {
            cache.record("$prefix$i", "0.2,0.3,0.8")
            cache.persist()
          }
        }
      }
      start.countDown()
      jobs.forEach { it.get(3, java.util.concurrent.TimeUnit.SECONDS) }
      val disk = JSONObject(file.readText())
      assertEquals(32, disk.length())
      for (prefix in listOf("a", "b")) {
        for (i in 0 until 16) assertEquals("0.2,0.3,0.8", disk.getString("$prefix$i"))
      }
    } finally { start.countDown(); writers.shutdownNow() }
  }

}
