/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Store asks for several versions at once, never more than four. */
class StoreParallelUpdatesTest {
  private val threads: ThreadPoolExecutor = storeVersionThreads()

  @After fun stop() { threads.shutdownNow() }

  @Test fun answersInAnyOrderKeepTheCatalogOrder() {
    val apps = (1..4).map { app("fixture.$it") }
    val others = CountDownLatch(3)
    val updates = scan(apps) { candidate ->
      if (candidate.packageName == "fixture.1") {
        assertTrue("The others wait behind the first", others.await(5, TimeUnit.SECONDS))
      } else others.countDown()
      9L
    }
    assertEquals(apps.map { it.packageName to 9L }, updates)
  }

  @Test fun fourAreAskedAtOnceAndNeverMore() {
    val active = AtomicInteger(); val most = AtomicInteger()
    val firstFour = CountDownLatch(4)
    val updates = scan((1..12).map { app("fixture.$it") }) {
      most.accumulateAndGet(active.incrementAndGet()) { a, b -> maxOf(a, b) }
      firstFour.countDown()
      assertTrue("Four requests never ran together", firstFour.await(5, TimeUnit.SECONDS))
      Thread.sleep(5)
      active.decrementAndGet()
      9L
    }
    assertEquals(12, updates.size)
    assertEquals(4, most.get())
  }

  @Test fun oneFailureIsOneMissingUpdate() {
    val updates = scan((1..5).map { app("fixture.$it") }) { candidate ->
      if (candidate.packageName == "fixture.2") throw IOException("no answer")
      9L
    }
    assertEquals(listOf("fixture.1", "fixture.3", "fixture.4", "fixture.5"), updates.map { it.first })
  }

  @Test fun anErrorIsNotMistakenForAServerThatDidNotAnswer() {
    assertThrows(OutOfMemoryError::class.java) {
      scan(listOf(app("fixture.1"))) { throw OutOfMemoryError("fixture") }
    }
  }

  @Test fun onlyInstalledAppsOtherThanTheLauncherAreAsked() {
    val asked = CopyOnWriteArrayList<String>()
    val apps = listOf(app(OWN), app("fixture.absent"), app("fixture.present"))
    val updates = catalogUpdates(CatalogUpdateRequest(apps, mapOf(OWN to 1L, "fixture.present" to 1L)), OWN,
        { throw AssertionError("The snapshot is enough") },
        { asked.add(it.packageName); 9L }, threads)
    assertEquals(listOf("fixture.present"), asked.toList())
    assertEquals(listOf("fixture.present" to 9L), updates)
  }

  @Test fun idleThreadsEnd() {
    assertTrue(threads.allowsCoreThreadTimeOut())
    assertTrue(threads.getKeepAliveTime(TimeUnit.SECONDS) in 1..30)
  }

  @Test fun overRealConnectionsFourAreOpenAtOnceInsteadOfOne() {
    assertEquals(1, mostOpenRequests(Executor { it.run() }, heldTogether = 1))
    assertEquals(4, mostOpenRequests(threads, heldTogether = 4))
  }

  /** Ten apps against a local server that answers nobody until [heldTogether] requests are open. */
  private fun mostOpenRequests(requests: Executor, heldTogether: Int): Int {
    val open = AtomicInteger(); val most = AtomicInteger()
    val together = CountDownLatch(heldTogether)
    val serverThreads = Executors.newCachedThreadPool()
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.executor = serverThreads
    server.createContext("/") { exchange ->
      most.accumulateAndGet(open.incrementAndGet()) { a, b -> maxOf(a, b) }
      together.countDown()
      val met = together.await(30, TimeUnit.SECONDS)
      // Before the answer: the client can only ask for the next one after it.
      open.decrementAndGet()
      val body = (if (met) """{"versionCode":9}""" else "{}").toByteArray()
      exchange.sendResponseHeaders(200, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    server.start()
    try {
      val base = "http://127.0.0.1:${server.address.port}/"
      val apps = (1..10).map { app("fixture.$it", base + it) }
      val updates = catalogUpdates(CatalogUpdateRequest(apps, apps.associate { it.packageName to 1L }), OWN,
          { throw AssertionError("The snapshot is enough") },
          { candidate -> StoreCatalog.latestVersionCode(candidate) { URL(it).readText() } }, requests)
      assertEquals(apps.map { it.packageName to 9L }, updates)
      return most.get()
    } finally {
      server.stop(0)
      serverThreads.shutdownNow()
    }
  }

  private fun scan(apps: List<CatalogApp>, latest: (CatalogApp) -> Long?): List<Pair<String, Long>> =
      catalogUpdates(CatalogUpdateRequest(apps, apps.associate { it.packageName to 1L }), OWN,
          { throw AssertionError("The snapshot is enough") }, latest, threads)

  private fun app(packageName: String, versionUrl: String? = null): CatalogApp = CatalogApp(
      name = packageName, packageName = packageName, source = "url", fdroidId = null, apkUrl = null,
      versionCode = null, versionUrl = versionUrl, description = "Fixture app", category = "Tests")

  private companion object { const val OWN = "com.immortal.launcher" }
}
