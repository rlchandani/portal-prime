/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The picture addresses of an older iCloud album come in batches of 25, three at a time, from a server in this JVM. */
class RemoteAlbumSideBySideTest {
  /** An album of [photos]; [answer] runs before a batch is answered, with its number, and gives the status. */
  private class Apple(private val photos: Int, private val answer: (Int) -> Int) : AutoCloseable {
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val active = AtomicInteger()
    val most = AtomicInteger()
    val asked = AtomicInteger()

    init {
      server.executor = threads
      server.createContext("/") { exchange ->
        try {
          val request = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
          if (exchange.requestURI.path.endsWith("/webstream")) reply(exchange, 200, stream()) else batch(exchange, request)
        } catch (_: java.io.IOException) {
          // A cancelled reader has gone.
        } finally {
          exchange.close()
        }
      }
      server.start()
    }

    private fun batch(exchange: HttpExchange, request: String) {
      asked.incrementAndGet()
      val now = active.incrementAndGet()
      most.updateAndGet { maxOf(it, now) }
      val guids = JSONObject(request).getJSONArray("photoGuids").let { list -> (0 until list.length()).map { list.getString(it) } }
      val status = try { answer(guids.first().drop(1).toInt() / 25) } finally { active.decrementAndGet() }
      reply(exchange, status, guids.joinToString(",", "{\"items\":{", "}}") { g ->
        "\"c${g.drop(1)}\":{\"url_location\":\"cdn.invalid\",\"url_path\":\"/${g.drop(1)}.jpg\"}"
      })
    }

    private fun stream() = (0 until photos).joinToString(",", "{\"streamName\":\"Trip\",\"photos\":[", "]}") {
      "{\"photoGuid\":\"g$it\",\"derivatives\":{\"2048\":{\"checksum\":\"c$it\"}}}"
    }

    private fun reply(exchange: HttpExchange, status: Int, body: String) {
      val bytes = body.toByteArray()
      exchange.sendResponseHeaders(status, bytes.size.toLong())
      exchange.responseBody.write(bytes)
    }

    /** Every request goes to this server. The stand-in counts for the calling thread only, which opens them all. */
    fun fetch(): RemoteAlbum.Album? =
        Mockito.mockStatic(Class.forName("com.immortal.launcher.PhotoSourceWorkKt")) { inv ->
          check(inv.method.name == "openPhotoSourceConnection") { inv.method.name }
          URL("http://127.0.0.1:${server.address.port}${(inv.arguments[0] as URL).file}").openConnection()
        }.use { RemoteAlbum.fetch("https://www.icloud.com/sharedalbum/#B1Fixture") }

    override fun close() {
      server.stop(0)
      threads.shutdownNow()
    }
  }

  private fun addresses(photos: Iterable<Int>) = photos.map { "https://cdn.invalid/$it.jpg" }

  @Test fun theOrderStaysWhenTheFirstBatchIsAnsweredLast() {
    val third = CountDownLatch(1)
    val sideBySide = AtomicReference<Boolean>()
    Apple(photos = 75) { batch ->
      if (batch == 0) sideBySide.set(third.await(5, TimeUnit.SECONDS))
      if (batch == 2) third.countDown()
      200
    }.use { apple ->
      assertEquals(addresses(0 until 75), apple.fetch()?.photoUrls)
      assertEquals("the third was asked for before the first had answered", true, sideBySide.get())
    }
  }

  @Test fun neverMoreThanThreeAtOnce() {
    val three = CountDownLatch(3)
    Apple(photos = 200) {
      three.countDown()
      three.await(5, TimeUnit.SECONDS)
      Thread.sleep(30) // long enough for a fourth to be seen beside them
      200
    }.use { apple ->
      assertEquals(addresses(0 until 200), apple.fetch()?.photoUrls)
      assertEquals(3, apple.most.get())
      assertEquals(8, apple.asked.get())
    }
  }

  @Test fun aBadBatchCostsOnlyItsOwnPhotos() = Apple(photos = 80) { if (it == 1) 500 else 200 }.use { apple ->
    assertEquals(addresses((0 until 25) + (50 until 80)), apple.fetch()?.photoUrls)
  }

  @Test fun anAlbumWithoutOneGoodBatchIsEmpty() = Apple(photos = 80) { 500 }.use { apple ->
    assertEquals(RemoteAlbum.Album("Trip", emptyList()), apple.fetch())
  }

  @Test fun cancellingStopsAllThreeAndAsksForNoMore() {
    val waiting = CountDownLatch(3)
    val release = CountDownLatch(1)
    Apple(photos = 200) { waiting.countDown(); release.await(20, TimeUnit.SECONDS); 200 }.use { apple ->
      val album = AtomicReference<RemoteAlbum.Album?>(RemoteAlbum.Album("not finished", emptyList()))
      val reader = Thread { album.set(apple.fetch()) }.apply { start() }
      try {
        assertTrue(waiting.await(5, TimeUnit.SECONDS))
        val workers = Thread.getAllStackTraces().keys.filter { it.name == RemoteAlbum.ASSET_THREAD }
        assertEquals(3, workers.size)
        reader.interrupt()
        (workers + reader).forEach { it.join(5_000); assertFalse("${it.name} still runs", it.isAlive) }
        assertNull(album.get())
        assertEquals(3, apple.asked.get())
      } finally {
        release.countDown()
      }
    }
  }
}
