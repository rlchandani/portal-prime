/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.NotifySources.Source
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotifySourcesTest {
  @get:Rule val tmp = TemporaryFolder()
  private val open: (File) -> Boolean = { false }
  private fun ip(s: String) = InetAddress.getByName(s)

  @Test fun onlyHouseholdAddressesCount() {
    listOf("192.168.1.4", "10.0.0.2", "172.16.9.9", "100.64.0.1", "100.127.255.1", "fd00::1").forEach {
      assertTrue(it, NotifySources.isHousehold(ip(it)))
    }
    listOf("8.8.8.8", "127.0.0.1", "::1", "169.254.169.254", "0.0.0.0", "100.63.0.1", "100.128.0.1", "2001:4860::1").forEach {
      assertFalse(it, NotifySources.isHousehold(ip(it)))
    }
  }

  @Test fun imagesComeFromTheHouseholdOrThePayloadItself() {
    assertEquals(Source.Remote("http://192.168.1.4:8123/local/a.jpg"), NotifySources.image("http://192.168.1.4:8123/local/a.jpg"))
    assertEquals(Source.Remote("https://homeassistant.local/a.jpg"), NotifySources.image("https://homeassistant.local/a.jpg"))
    assertTrue(NotifySources.image("data:image/png;base64,AAAA") is Source.Inline)
    listOf("http://8.8.8.8/a.jpg", "http://127.0.0.1:8723/info", "http://[::1]/a", "http://u:p@192.168.1.4/a",
        "ftp://192.168.1.4/a", "file:///sdcard/a.jpg", "/sdcard/a.jpg", "content://media/1", "data:text/html,x", "").forEach {
      assertNull(it, NotifySources.image(it))
    }
  }

  @Test fun soundFilesFollowTheFleetFileRules() {
    val file = tmp.newFile("ding dong.mp3")
    assertEquals(Source.LocalFile(file), NotifySources.sound(file.path, open))
    assertEquals(Source.LocalFile(file), NotifySources.sound(file.toURI().toString(), open))
    assertNull("private", NotifySources.sound(file.path) { true })
    assertNull("a folder", NotifySources.sound(tmp.root.path, open))
    assertNull("missing", NotifySources.sound(file.path + "x", open))
    listOf("/data/data/com.immortal.launcher/shared_prefs/fleet_agent.xml", "/proc/self/fd/3").forEach {
      assertNull(it, NotifySources.sound(it))
    }
  }

  @Test fun onlyAndroidsOwnSoundProvidersMayBeNamed() {
    assertNotNull(NotifySources.sound("content://media/internal/audio/media/12"))
    assertNotNull(NotifySources.sound("content://settings/system/notification_sound"))
    assertNull(NotifySources.sound("content://com.immortal.launcher.files/secret"))
    assertNull(NotifySources.sound("android.resource://com.immortal.launcher/1"))
    assertNull(NotifySources.sound("http://8.8.8.8/a.mp3"))
  }

  private fun served(status: Int = 200, body: ByteArray = ByteArray(10), location: String? = null, block: (String) -> Unit) {
    val server = HttpServer.create(InetSocketAddress(ip("127.0.0.1"), 0), 0)
    server.createContext("/") { x ->
      location?.let { x.responseHeaders.add("Location", it) }
      x.sendResponseHeaders(status, 0) // chunked: the length is not announced
      runCatching { x.responseBody.use { it.write(body) } }
    }
    server.start()
    try { block("http://nas.local:${server.address.port}/a") } finally { server.stop(0) }
  }

  private fun fetch(url: String, max: Int = 100, allowed: (InetAddress) -> Boolean = { true }) =
      HouseholdFetch.bytes(url, max, 5_000, { emptyList() }, { a, _ -> allowed(a) }) { listOf(ip("127.0.0.1")) }

  @Test fun fetchConnectsToTheCheckedAddress() = served { url -> assertArrayEquals(ByteArray(10), fetch(url)) }

  @Test fun fetchRefusesOutsidersRedirectsErrorsAndBigReplies() {
    served { assertRefused("household") { fetch(it) { false } } }
    served(status = 302, location = "http://nas.local/b") { assertRefused("302") { fetch(it) } }
    served(status = 404) { assertRefused("404") { fetch(it) } }
    served(body = ByteArray(101)) { assertRefused("too large") { fetch(it) } }
  }

  /** A home server often has a private IPv4 and a public IPv6 address: use the first, never the second. */
  @Test fun onlyTheHouseholdAnswersAreConnectedTo() = served { url ->
    val home = ip("127.0.0.1")
    val bytes = HouseholdFetch.bytes(url, 100, 5_000, { emptyList() }, { a, _ -> a == home }) { listOf(ip("2001:db8::1"), home) }
    assertArrayEquals(ByteArray(10), bytes)
    assertRefused("household") {
      HouseholdFetch.bytes("http://outside.example/a", 100, 1_000, { emptyList() }) { listOf(ip("8.8.8.8"), ip("2001:4860::1")) }
    }
  }

  @Test fun thePortalNeverFetchesFromItself() {
    val own = listOf(ip("192.168.1.20"), ip("fd00::20"))
    assertFalse(NotifySources.mayConnect(ip("192.168.1.20"), own))
    assertFalse(NotifySources.mayConnect(ip("fd00::20"), own))
    assertTrue(NotifySources.mayConnect(ip("192.168.1.4"), own))
    assertRefused("household") {
      HouseholdFetch.bytes("http://portal.local/a", 100, 1_000, { own }) { listOf(ip("192.168.1.20")) }
    }
  }

  @Test fun picturesAreDecodedSmallOrNotAtAll() {
    assertEquals(1, NotifyImage.sampleSize(512, 300))
    assertEquals(2, NotifyImage.sampleSize(513, 300))
    listOf(4000 to 3000, 1 to 40_000, 9_999 to 5_000, 1025 to 1).forEach { (w, h) ->
      val sample = NotifyImage.sampleSize(w, h)!!
      assertTrue("$w x $h / $sample", maxOf(w, h).toDouble() / sample <= NotifyImage.MAX_EDGE_PX)
    }
    listOf(-1 to -1, 0 to 5, 30_000 to 30_000, Int.MAX_VALUE to Int.MAX_VALUE).forEach { (w, h) ->
      assertNull("$w x $h", NotifyImage.sampleSize(w, h))
    }
    assertEquals(NotifyImage.BLOCKED, NotifyImage.problem(HouseholdFetch.NotHousehold()))
    assertEquals(NotifyImage.FAILED, NotifyImage.problem(IOException("HTTP 404")))
  }

  @Test fun aSoundIsStoppedAfterHalfAMinuteButNeverTheNextOne() {
    val timers = ArrayList<Pair<Long, () -> Unit>>()
    val limit = PlaybackLimit { ms, block -> timers += ms to block }
    val stopped = ArrayList<String>()
    limit.start { stopped += "loop" }
    assertEquals(30_000L, timers[0].first)
    limit.end()
    limit.start { stopped += "second" }
    timers[0].second()
    assertTrue(stopped.isEmpty())
    timers[1].second(); timers[1].second()
    assertEquals(listOf("second"), stopped)
  }

  private fun assertRefused(why: String, block: () -> Unit) {
    val error = runCatching(block).exceptionOrNull()
    assertTrue("$error", error is IOException && why in error.message.orEmpty())
  }
}
