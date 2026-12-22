/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import org.junit.Assert.*
import org.junit.Test

class RemoteStaticAssetTest {
  private val bytes = "export const greeting = 'Your home within reach';\n".repeat(800).toByteArray()
  private fun body(reply: RemoteAssetReply): ByteArray = ByteArrayOutputStream().also { reply.writeTo(it) }.toByteArray()
  private fun decoded(reply: RemoteAssetReply): ByteArray = GZIPInputStream(ByteArrayInputStream(body(reply))).use { it.readBytes() }
  private fun tag(reply: RemoteAssetReply): String = checkNotNull(reply.headers["ETag"])

  @Test fun absentOrEmptyEncodingPreservesIdentityWithoutCompression() {
    val calls = AtomicInteger()
    val asset = RemoteStaticAsset(bytes) { calls.incrementAndGet(); gzipRemoteAssetBytes(it) }
    for (header in listOf(null, "", "identity", "br")) {
      val reply = asset.reply(header)
      assertEquals(200, reply.status); assertNull(reply.headers["Content-Encoding"])
      assertArrayEquals(bytes, body(reply)); assertEquals(bytes.size.toLong(), reply.contentLength)
    }
    assertEquals(0, calls.get())
  }

  @Test fun gzipRoundTripsAndReducesPayload() {
    val reply = RemoteStaticAsset(bytes).reply("gzip, deflate, br")
    assertEquals("gzip", reply.headers["Content-Encoding"])
    assertArrayEquals(bytes, decoded(reply))
    assertTrue(reply.contentLength < bytes.size / 2)
    assertEquals(body(reply).size.toLong(), reply.contentLength)
  }

  @Test fun explicitIdentityPreferenceAvoidsCompression() {
    val calls = AtomicInteger()
    val reply = RemoteStaticAsset(bytes) { calls.incrementAndGet(); gzipRemoteAssetBytes(it) }
        .reply("gzip;q=0.5, identity;q=1")
    assertNull(reply.headers["Content-Encoding"]); assertArrayEquals(bytes, body(reply))
    assertEquals(0, calls.get())
  }

  @Test fun disabledGzipOverridesWildcard() {
    val reply = RemoteStaticAsset(bytes).reply("gzip;q=0, *;q=1")
    assertNull(reply.headers["Content-Encoding"]); assertArrayEquals(bytes, body(reply))
  }

  @Test fun wildcardAndCaseInsensitiveQualityAllowGzip() {
    val asset = RemoteStaticAsset(bytes)
    for (header in listOf("*", "GZIP ; Q=1", "gzip;q=0.001", "*;q=0, gzip;q=1")) {
      val reply = asset.reply(header)
      assertEquals("gzip", reply.headers["Content-Encoding"]); assertArrayEquals(bytes, decoded(reply))
    }
  }

  @Test fun neitherAcceptableReturns406WithoutBody() {
    val asset = RemoteStaticAsset(bytes)
    for (header in listOf("*;q=0", "gzip;q=0, identity;q=0", "identity;q=0, br")) {
      val reply = asset.reply(header)
      assertEquals(406, reply.status); assertEquals(0L, reply.contentLength)
      assertEquals(0, body(reply).size); assertNull(reply.headers["ETag"])
    }
  }

  @Test fun compressedOnlyClientGetsGzipEvenForTinyPayload() {
    val source = byteArrayOf(42)
    val reply = RemoteStaticAsset(source).reply("identity;q=0, gzip")
    assertEquals("gzip", reply.headers["Content-Encoding"]); assertArrayEquals(source, decoded(reply))
  }

  @Test fun tinyPayloadAvoidsLargerGzipWhenIdentityAllowed() {
    val source = byteArrayOf(42)
    val reply = RemoteStaticAsset(source).reply("gzip")
    assertNull(reply.headers["Content-Encoding"]); assertArrayEquals(source, body(reply))
  }

  @Test fun weakAndStrongIdentityTagsReturnBodyless304() {
    val asset = RemoteStaticAsset(bytes); val original = asset.reply("identity")
    for (validator in listOf(tag(original), "W/" + tag(original), "\"other\", W/" + tag(original), "*")) {
      val reply = asset.reply("identity", validator)
      assertEquals(304, reply.status); assertEquals(0, body(reply).size)
      assertEquals(original.contentLength, reply.contentLength); assertEquals(tag(original), tag(reply))
    }
  }

  @Test fun gzipTagReturns304WithCodedRepresentationLength() {
    val asset = RemoteStaticAsset(bytes); val original = asset.reply("gzip")
    val reply = asset.reply("gzip", tag(original))
    assertEquals(304, reply.status); assertEquals(0, body(reply).size)
    assertEquals(original.contentLength, reply.contentLength)
    assertEquals("gzip", reply.headers["Content-Encoding"])
  }

  @Test fun identityAndGzipValidatorsStayDistinct() {
    val asset = RemoteStaticAsset(bytes)
    val identity = asset.reply("identity"); val gzip = asset.reply("gzip")
    assertNotEquals(tag(identity), tag(gzip))
    assertEquals(200, asset.reply("gzip", tag(identity)).status)
    assertEquals(200, asset.reply("identity", tag(gzip)).status)
  }

  @Test fun changedContentInvalidatesOldValidators() {
    val old = RemoteStaticAsset(bytes); val fresh = RemoteStaticAsset(bytes + 42)
    for (encoding in listOf("identity", "gzip")) {
      assertNotEquals(tag(old.reply(encoding)), tag(fresh.reply(encoding)))
      assertEquals(200, fresh.reply(encoding, tag(old.reply(encoding))).status)
    }
  }

  @Test fun quotedCommaWildcardIsNotAConditionalWildcard() {
    val asset = RemoteStaticAsset(bytes)
    assertEquals(200, asset.reply("identity", "\"prefix,*,suffix\"").status)
    assertEquals(304, asset.reply("identity", "\"prefix,*,suffix\", " + tag(asset.reply("identity"))).status)
  }

  @Test fun malformedValidatorsCannotSuppressTheBody() {
    val asset = RemoteStaticAsset(bytes); val own = tag(asset.reply("identity"))
    for (validator in listOf("\"unterminated", "w/" + own, "*, \"other\"", own + ", \"unfinished")) {
      assertEquals(200, asset.reply("identity", validator).status)
    }
  }

  @Test fun twentyWarmRequestsCompressOnce() {
    val calls = AtomicInteger()
    val asset = RemoteStaticAsset(bytes) { calls.incrementAndGet(); gzipRemoteAssetBytes(it) }
    val first = body(asset.reply("gzip"))
    repeat(19) { assertArrayEquals(first, body(asset.reply("gzip"))) }
    assertEquals(1, calls.get())
  }

  @Test fun eightConcurrentRequestsShareOneCompression() {
    val calls = AtomicInteger(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
    val asset = RemoteStaticAsset(bytes) {
      calls.incrementAndGet(); entered.countDown(); check(release.await(2, TimeUnit.SECONDS)); gzipRemoteAssetBytes(it)
    }
    val pool = Executors.newFixedThreadPool(8)
    try {
      val futures = (1..8).map { pool.submit<ByteArray> { body(asset.reply("gzip")) } }
      assertTrue(entered.await(1, TimeUnit.SECONDS)); release.countDown()
      val first = futures.first().get(2, TimeUnit.SECONDS)
      futures.forEach { assertArrayEquals(first, it.get(2, TimeUnit.SECONDS)) }
      assertEquals(1, calls.get())
    } finally { release.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS)) }
  }

  @Test fun differentAssetsCompressConcurrently() {
    val both = CountDownLatch(2); val release = CountDownLatch(1)
    val encode: (ByteArray) -> ByteArray = { both.countDown(); check(release.await(2, TimeUnit.SECONDS)); gzipRemoteAssetBytes(it) }
    val first = RemoteStaticAsset(bytes, encode); val second = RemoteStaticAsset(bytes + 42, encode)
    val pool = Executors.newFixedThreadPool(2)
    try {
      val a = pool.submit { first.reply("gzip") }; val b = pool.submit { second.reply("gzip") }
      assertTrue(both.await(1, TimeUnit.SECONDS)); release.countDown()
      a.get(2, TimeUnit.SECONDS); b.get(2, TimeUnit.SECONDS)
    } finally { release.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS)) }
  }

  @Test fun compressionFailureFallsBackOnlyWhenIdentityAllowed() {
    val calls = AtomicInteger()
    val asset = RemoteStaticAsset(bytes) { calls.incrementAndGet(); throw IllegalStateException("encoder failed") }
    val allowed = asset.reply("gzip")
    assertEquals(200, allowed.status); assertArrayEquals(bytes, body(allowed))
    assertEquals(406, asset.reply("gzip, identity;q=0").status)
    assertEquals(1, calls.get())
  }

  @Test fun inputAndEncoderBuffersCannotPoisonCachedBodies() {
    val source = bytes.copyOf(); val coded = gzipRemoteAssetBytes(bytes)
    val asset = RemoteStaticAsset(source) { input -> input.fill(0); coded }
    source.fill(0)
    val first = body(asset.reply("gzip")); coded.fill(0)
    assertArrayEquals(bytes, body(asset.reply("identity")))
    assertArrayEquals(first, body(asset.reply("gzip")))
    assertArrayEquals(bytes, decoded(asset.reply("gzip")))
  }

  @Test fun invalidOrConflictingQualityNeverEnablesDisabledGzip() {
    val asset = RemoteStaticAsset(bytes)
    for (header in listOf("gzip;q=2", "gzip;q=NaN", "gzip;q=0,gzip;q=1", "gzip;q=0.0000")) {
      assertNull(asset.reply(header).headers["Content-Encoding"])
    }
  }

  @Test fun cacheHeadersStayPresentOn200304And406() {
    val asset = RemoteStaticAsset(bytes)
    for (reply in listOf(asset.reply("identity"), asset.reply("identity", "*"), asset.reply("*;q=0"))) {
      assertEquals("no-cache", reply.headers["Cache-Control"])
      assertEquals("nosniff", reply.headers["X-Content-Type-Options"])
      assertEquals("Accept-Encoding", reply.headers["Vary"])
    }
  }

  @Test fun conditionalReplyFramesThroughTheRealHttpWriter() {
    val reply = RemoteStaticAsset(bytes).reply("identity", "*")
    val response = FleetHttpServer.Response.stream(reply.status, "text/javascript; charset=utf-8",
        reply.contentLength, reply.headers) { reply.writeTo(it) }
    val output = ByteArrayOutputStream()
    val server = FleetHttpServer(0) { error("unused handler") }
    FleetHttpServer::class.java.getDeclaredMethod("writeResponse", OutputStream::class.java,
        FleetHttpServer.Response::class.java, String::class.java).apply { isAccessible = true }
        .invoke(server, output, response, null)
    val wire = output.toString("ISO-8859-1")
    assertTrue(wire.startsWith("HTTP/1.1 304 Not Modified\r\n"))
    assertTrue(wire.contains("Content-Length: ${bytes.size}\r\n"))
    assertTrue(wire.contains("Vary: Accept-Encoding, Origin\r\n"))
    assertTrue(wire.endsWith("\r\n\r\n"))
  }
}
