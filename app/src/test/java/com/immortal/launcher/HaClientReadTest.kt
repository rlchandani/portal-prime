/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** Reading all tiles of the Home Assistant card, against a made-up server on this machine. */
class HaClientReadTest {

  /** [handle] runs while the request is open, and gives the body of the reply. */
  private class House(private val handle: (String) -> String) : AutoCloseable {
    val asked = CopyOnWriteArrayList<String>()
    val open = AtomicInteger()
    val mostOpen = AtomicInteger()
    private val workers = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
      executor = workers
      createContext("/api/states/") { exchange ->
        val id = exchange.requestURI.path.substringAfterLast('/')
        asked += id
        val now = open.incrementAndGet()
        mostOpen.accumulateAndGet(now) { a, b -> maxOf(a, b) }
        // Closed before the reply leaves, so the next request can't be counted beside this one.
        val body = try { handle(id).toByteArray() } finally { open.decrementAndGet() }
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }
      start()
    }
    val context: Context = context("http://127.0.0.1:${server.address.port}")

    override fun close() {
      server.stop(0)
      workers.shutdownNow()
    }

    private fun context(url: String): Context {
      val prefs = mock(SharedPreferences::class.java)
      `when`(prefs.getString("base_url", "")).thenReturn(url)
      `when`(prefs.getString("token", "")).thenReturn("example")
      val context = mock(Context::class.java)
      `when`(context.getSharedPreferences("immortal_ha", Context.MODE_PRIVATE)).thenReturn(prefs)
      return context
    }
  }

  private fun tiles(count: Int) = List(count) { "light.example_$it" }

  private fun on(id: String) = JSONObject().put("entity_id", id).put("state", "on").toString()

  @Test
  fun `one slow tile does not hold up the others, and the order stays`() {
    val ids = tiles(8)
    val others = CountDownLatch(ids.size - 1)
    val othersCameFirst = CountDownLatch(1)
    House { id ->
      if (id != ids.first()) others.countDown()
      else if (others.await(WAIT_S, TimeUnit.SECONDS)) othersCameFirst.countDown()
      on(id)
    }.use { house ->
      val states = HaClient.fetchStates(house.context, ids)
      assertEquals("the other seven were asked while the first was open", 0L, othersCameFirst.count)
      assertEquals(ids, states.map { it.entityId })
    }
  }

  @Test
  fun `four requests at once and never more`() {
    val ids = tiles(12)
    val four = CyclicBarrier(4)
    // Breaks, and so gives no state, when fewer than four are open together.
    House { id -> four.await(WAIT_S, TimeUnit.SECONDS); on(id) }.use { house ->
      assertEquals(ids, HaClient.fetchStates(house.context, ids).map { it.entityId })
      assertEquals(4, house.mostOpen.get())
      assertEquals("each tile is asked once", ids, house.asked.sortedBy { ids.indexOf(it) })
    }
  }

  /** An unreadable reply, because a refused request writes to Log, which other threads don't have here. */
  @Test
  fun `a tile that fails is left out and the rest stay in order`() {
    val ids = tiles(6)
    House { id -> if (id == ids[2]) "not json" else on(id) }.use { house ->
      assertEquals(ids - ids[2], HaClient.fetchStates(house.context, ids).map { it.entityId })
      assertEquals(ids.size, house.asked.size)
    }
  }

  @Test
  fun `cancelled in the middle asks for nothing more and leaves nothing running`() {
    val cancelled = CancellationException("Home was left")
    val stop = CountDownLatch(1)
    val four = CyclicBarrier(4) { stop.countDown() }
    House { id -> four.await(WAIT_S, TimeUnit.SECONDS); on(id) }.use { house ->
      try {
        HaClient.fetchStates(house.context, tiles(8), checkCancelled = { if (stop.count == 0L) throw cancelled })
        fail("Cancellation must escape")
      } catch (actual: CancellationException) {
        assertSame(cancelled, actual)
      }
      assertEquals(4, house.asked.size)
      assertEquals(0, house.open.get())
    }
  }

  @Test
  fun `the read of the card stops when its coroutine is cancelled`() {
    val fourOpen = CountDownLatch(4)
    val reply = CountDownLatch(1)
    House { id -> fourOpen.countDown(); reply.await(WAIT_S, TimeUnit.SECONDS); on(id) }.use { house ->
      runBlocking {
        val read = launch(Dispatchers.Default) { HaCardLink(house.context).read(tiles(8)) }
        assertTrue(fourOpen.await(WAIT_S, TimeUnit.SECONDS))
        read.cancel()
        reply.countDown()
        read.join()
      }
      assertEquals(4, house.asked.size)
      assertEquals(0, house.open.get())
    }
  }

  /**
   * Before: one tile after the other, as the card read until now. After: [HaClient.fetchStates], the middle one of
   * three. Reading side by side is not worth it if six tiles took under [WORTH_IT_MS] before.
   */
  @Test
  fun `a full read with a server that takes 150 ms`() {
    House { id -> Thread.sleep(SERVER_MS); on(id) }.use { house ->
      HaClient.fetchState(house.context, "light.warm_up")
      for (count in listOf(1, 4, 6, 8)) {
        val ids = tiles(count)
        val before = millis { assertEquals(count, ids.mapNotNull { HaClient.fetchState(house.context, it) }.size) }
        val after = List(3) { millis { assertEquals(count, HaClient.fetchStates(house.context, ids).size) } }.sorted()[1]
        println("HA_READ tiles=$count server=${SERVER_MS}ms before=${before}ms after=${after}ms")
        if (count == 6) assertTrue("before: $before ms", before >= WORTH_IT_MS)
        if (count >= 4) assertTrue("$count tiles: $before ms before, $after ms after", after * 2 < before)
      }
    }
  }

  private fun millis(work: () -> Unit): Long {
    val start = System.nanoTime()
    work()
    return (System.nanoTime() - start) / 1_000_000
  }

  private companion object {
    /** Only reached when a test fails. */
    const val WAIT_S = 5L
    const val SERVER_MS = 150L
    const val WORTH_IT_MS = 300L
  }
}
