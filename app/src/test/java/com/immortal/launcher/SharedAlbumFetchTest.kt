/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** Whole shared-album fetches against scripted provider replies; nothing leaves the JVM. */
class SharedAlbumFetchTest {
  private class Reply(val body: String, val code: Int = 200, val headers: Map<String, String> = emptyMap())

  private class Connection(url: URL, private val reply: Reply) : HttpURLConnection(url) {
    override fun getOutputStream() = ByteArrayOutputStream()
    override fun getInputStream() = ByteArrayInputStream(reply.body.toByteArray())
    override fun getContentLengthLong() = -1L
    override fun getResponseCode() = reply.code
    override fun getHeaderField(name: String): String? = reply.headers[name]
    override fun connect() {}
    override fun disconnect() {}
    override fun usingProxy() = false
  }

  /** Fetches [shareUrl] with one of [replies] per request, in order; returns the album and the connections used. */
  private fun fetch(shareUrl: String, vararg replies: Reply): Pair<RemoteAlbum.Album?, List<HttpURLConnection>> {
    val opened = ArrayList<HttpURLConnection>()
    val album = Mockito.mockStatic(Class.forName("com.immortal.launcher.PhotoSourceWorkKt")) { inv ->
      check(inv.method.name == "openPhotoSourceConnection") { inv.method.name }
      Connection(inv.arguments[0] as URL, replies[opened.size]).also { opened += it }
    }.use { RemoteAlbum.fetch(shareUrl) }
    assertEquals("every scripted reply was asked for", replies.size, opened.size)
    return album to opened
  }

  private fun fetchGoogle() = fetch("https://photos.app.goo.gl/fixture",
      Reply(""), // the share link resolves to itself
      Reply("""<title>Trip - Google Photos</title> "AF1Qa1Fixture" "$GOOGLE_TOKEN"
          https://lh3.googleusercontent.com/ogw/GeneratedAccount=s83
          https://lh3.googleusercontent.com/pw/one=w400-h300-no"""),
      Reply("""https://lh3.googleusercontent.com/ogw/GeneratedAccount=s32-c
          https://lh3.googleusercontent.com/pw/two=w400-h300-no"""))

  @Test fun theAccountAvatarOnAGoogleAlbumPageIsNotAPhoto() {
    assertEquals(
        listOf("one", "two").map { "https://lh3.googleusercontent.com/pw/$it=w1920-h1920-no" },
        fetchGoogle().first?.photoUrls)
  }

  /** Apple needs about 14 s to build a 116-photo album's reply; every metadata request must outwait that. */
  private fun assertPatient(connections: List<HttpURLConnection>) = connections.forEach {
    assertTrue("${it.url} waits ${it.readTimeout} ms", it.readTimeout >= 30_000)
    assertEquals("${it.url} still finds a dead host quickly", 8_000, it.connectTimeout)
  }

  @Test fun aSlowICloudAlbumIsWaitedForOnItsFirstHostAndAfterARedirect() {
    val stream = """{"streamName":"Trip","photos":[{"photoGuid":"g","derivatives":{"2048":{"checksum":"c"}}}]}"""
    val assets = """{"items":{"c":{"url_location":"cdn.invalid","url_path":"/one.jpg"}}}"""
    val direct = fetch(ICLOUD, Reply(stream), Reply(assets))
    val redirected = fetch(ICLOUD,
        Reply("", 330, mapOf("X-Apple-MMe-Host" to "p99-sharedstreams.icloud.com")), Reply(stream), Reply(assets))
    for ((album, connections) in listOf(direct, redirected)) {
      assertEquals(listOf("https://cdn.invalid/one.jpg"), album?.photoUrls)
      assertPatient(connections)
    }
  }

  @Test fun aSlowGoogleAlbumPageAndItsNextPagesAreWaitedFor() =
      assertPatient(fetchGoogle().second.drop(1)) // the first only follows the short link

  // --- the wait must not hold up the photos -------------------------------------------------

  /** A running frame on a shared album (its link is no provider's, so a real fetch answers null at once). */
  private fun frame(mode: String, block: (PhotoFrameGoldenRig) -> Unit) {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to mode, "interval_sec" to 3600, "source" to ScreensaverConfig.SOURCE_URL,
        "album_url" to "https://share.test/album", "album_refresh_min" to 15))
    try {
      rig.create(); rig.buildQuietly(); rig.start()
      if (rig.loads.isNotEmpty()) rig.deliver() // the first built-in photo; engine styles load none
      rig.discover(RemoteAlbum.Album("Trip", listOf("https://cdn.test/1", "https://cdn.test/2")))
      rig.advance(0)
      block(rig)
    } finally { rig.close() }
  }

  /** The worker fetching the album, which must not be the one that decodes the photos. */
  private fun PhotoFrameGoldenRig.albumWorker(): PhotoFrameGoldenRig.Worker {
    assertEquals("photo worker is free", 0, workers.getValue("io").queue.size)
    return workers.values.single { it.name !in listOf("meta", "transcode", "cancel") && it.queue.isNotEmpty() }
  }

  private fun PhotoFrameGoldenRig.answerAlbumFetch() { drain(albumWorker().name); advance(0) }

  @Test fun refreshingTheAlbumLeavesThePhotoWorkerFree() {
    for (mode in listOf(ScreensaverConfig.MODE_SMART, "polaroid")) frame(mode) { r ->
      repeat(2) {
        r.advance(15 * 60_000L)
        r.answerAlbumFetch()
        assertTrue("$mode refreshes again", r.main.pending().contains(15 * 60_000L))
      }
    }
  }

  @Test fun renewingExpiredPhotoLinksLeavesThePhotoWorkerFree() = frame(ScreensaverConfig.MODE_SMART) { r ->
    repeat(2) { r.failLoad() }
    r.answerAlbumFetch()
    assertTrue("an unreachable album still falls back", r.loads.last().asset.key.startsWith("feed"))
  }

  @Test fun stoppingTheFrameStopsItsAlbumFetch() = frame(ScreensaverConfig.MODE_SMART) { r ->
    r.advance(15 * 60_000L)
    val album = r.albumWorker()
    r.controller.stop()
    assertTrue(album.isShutdown)
  }

  companion object {
    private const val ICLOUD = "https://www.icloud.com/sharedalbum/#B1Fixture"
    private const val GOOGLE_TOKEN = "CGeneratedContinuationToken0123456789"
  }
}
