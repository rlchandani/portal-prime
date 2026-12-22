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

  companion object {
    private const val GOOGLE_TOKEN = "CGeneratedContinuationToken0123456789"
  }
}
