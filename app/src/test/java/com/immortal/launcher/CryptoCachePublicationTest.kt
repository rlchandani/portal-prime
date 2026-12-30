/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLClassLoader
import java.net.URLStreamHandler
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** Actual fetch, HTTP reader and raw cache with generated responses; no provider requests. */
class CryptoCachePublicationTest {
  @Test fun generatedResponsesPreserveCachePublicationContract() {
    val paths = mutableSetOf<String>()
    paths.addAll(System.getProperty("java.class.path").split(java.io.File.pathSeparator))
    var loader: ClassLoader? = javaClass.classLoader
    while (loader != null) {
      if (loader is URLClassLoader) paths.addAll(loader.urLs.map { java.io.File(it.toURI()).path })
      loader = loader.parent
    }
    val log = java.io.File.createTempFile("crypto-cache-fixture-", ".log")
    val process = ProcessBuilder(
        java.io.File(System.getProperty("java.home"), "bin/java").path,
        "-cp", paths.joinToString(java.io.File.pathSeparator),
        "com.immortal.launcher.CryptoCachePublicationProcess")
        .redirectErrorStream(true).redirectOutput(log).start()
    try {
      assertTrue("Generated child exceeded its deadline", process.waitFor(30, TimeUnit.SECONDS))
      val output = log.readText()
      System.out.println(output)
      assertEquals(output, 0, process.exitValue())
      assertTrue(output, output.contains("CRYPTO_CASES tests=15 failures=0"))
    } finally {
      if (process.isAlive) {
        process.destroyForcibly()
        process.waitFor(5, TimeUnit.SECONDS)
      }
      log.delete()
    }
  }

  /** Isolated JVM owns its URL factory; no global transport change reaches other suites. */
  class GeneratedCases {
    private val coins = listOf(CryptoConfig.Coin("bitcoin", "XBT"))
    private val key = "crypto_markets:bitcoin"
    private val oldBody = """[{"id":"bitcoin","symbol":"btc","current_price":123.0}]"""
    private val oldQuote = CryptoFeed.Quote("bitcoin", "XBT", 123.0, null)

    /** A Portal whose old preferences hold [body]; its first read moves that into a file. */
    private fun portal(body: String? = oldBody, stamp: Long = 1L): Context {
      val prefs =
          ScreensaverTestPrefs(
              if (body == null) emptyMap() else mapOf("v:$key" to body, "t:$key" to stamp))
      val context = prefs.context
      Mockito.`when`(context.getSharedPreferences("immortal_http_cache", Context.MODE_PRIVATE))
          .thenReturn(prefs)
      Mockito.`when`(context.deleteSharedPreferences("immortal_http_cache")).thenReturn(true)
      Mockito.`when`(context.noBackupFilesDir)
          .thenReturn(java.nio.file.Files.createTempDirectory(CryptoCachePublicationProcess.folder.toPath(), "portal").toFile())
      return context
    }

    private fun assertSaved(context: Context, body: String?, stamp: Long?) {
      assertEquals(body, HttpCache.get(context, key))
      assertEquals(stamp, HttpCache.updatedAt(context, key))
    }

    private fun response(
        body: String?,
        block: (HttpURLConnection, MutableList<String>) -> Unit,
    ) {
      val connection = Mockito.mock(HttpURLConnection::class.java)
      if (body == null) {
        Mockito.`when`(connection.responseCode).thenThrow(IOException("Generated offline response"))
      } else {
        Mockito.`when`(connection.responseCode).thenReturn(200)
        Mockito.`when`(connection.inputStream)
            .thenAnswer { ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)) }
      }
      val requests = mutableListOf<String>()
      Mockito.mockStatic(Log::class.java).use {
        CryptoCachePublicationProcess.connection = connection
        CryptoCachePublicationProcess.requests = requests
        try {
          block(connection, requests)
        } finally {
          CryptoCachePublicationProcess.connection = null
        }
      }
    }

    private fun preservesOld(body: String) {
      val context = portal()
      response(body) { connection, requests ->
        assertEquals(listOf(oldQuote), CryptoFeed.fetch(context, coins))
        assertSaved(context, oldBody, 1L)
        assertEquals(
            listOf(
                "https://api.coingecko.com/api/v3/coins/markets?vs_currency=usd&ids=bitcoin" +
                    "&sparkline=true&price_change_percentage=24h"),
            requests)
        Mockito.verify(connection).disconnect()
      }
      response(null) { _, requests ->
        assertEquals(listOf(oldQuote), CryptoFeed.fetch(context, coins))
        assertEquals(1, requests.size)
        assertSaved(context, oldBody, 1L)
      }
    }

    fun html200PreservesPriorPricesAndOfflineFallback() {
      preservesOld("<html><body>Generated upstream error</body></html>")
    }

    fun truncated200PreservesPriorPricesAndOfflineFallback() {
      preservesOld("""[{"id":"bitcoin","current_price":456""")
    }

    fun object200PreservesPriorPricesAndOfflineFallback() {
      preservesOld("""{"error":"Generated rate limit"}""")
    }

    fun emptyBody200PreservesPriorPricesAndOfflineFallback() {
      preservesOld("")
    }

    fun firstInvalidResponseDoesNotPublishValueOrTimestamp() {
      val context = portal(body = null)
      response("""{"error":"Generated error"}""") { _, requests ->
        assertTrue(CryptoFeed.fetch(context, coins).isEmpty())
        assertEquals(1, requests.size)
        assertSaved(context, null, null)
      }
    }

    fun validReplacementPublishesAndRetainsConfiguredLabels() {
      val context = portal()
      val fresh = """[{"id":"bitcoin","symbol":"btc","current_price":456.0}]"""
      response(fresh) { _, requests ->
        assertEquals(
            listOf(CryptoFeed.Quote("bitcoin", "XBT", 456.0, null)),
            CryptoFeed.fetch(context, coins))
        assertEquals(1, requests.size)
        assertEquals(fresh, HttpCache.get(context, key))
        assertTrue(checkNotNull(HttpCache.updatedAt(context, key)) > 1L)
      }
    }

    private fun publishesEmpty(body: String) {
      val context = portal()
      var savedAt: Long? = null
      response(body) { _, requests ->
        assertTrue(CryptoFeed.fetch(context, coins).isEmpty())
        assertEquals(1, requests.size)
        assertEquals(body, HttpCache.get(context, key))
        savedAt = HttpCache.updatedAt(context, key)
        assertTrue(checkNotNull(savedAt) > 1L)
      }
      response(null) { _, requests ->
        assertTrue(CryptoFeed.fetch(context, coins).isEmpty())
        assertTrue(requests.isEmpty())
        assertSaved(context, body, savedAt)
      }
    }

    fun validEmptyArrayReplacesOldPrices() {
      publishesEmpty("[]")
    }

    fun validArrayOmittingConfiguredCoinReplacesOldPrices() {
      publishesEmpty("""[{"id":"ethereum","symbol":"eth","current_price":789.0}]""")
    }

    fun freshCacheSkipsTransportAndPublication() {
      val stamp = System.currentTimeMillis()
      val context = portal(stamp = stamp)
      response(null) { connection, requests ->
        assertEquals(listOf(oldQuote), CryptoFeed.fetch(context, coins))
        assertTrue(requests.isEmpty())
        assertSaved(context, oldBody, stamp)
        Mockito.verifyNoInteractions(connection)
      }
    }

    fun ordinaryOfflineFetchPreservesExpiredCache() {
      val context = portal()
      response(null) { connection, requests ->
        assertEquals(listOf(oldQuote), CryptoFeed.fetch(context, coins))
        assertEquals(1, requests.size)
        assertSaved(context, oldBody, 1L)
        Mockito.verify(connection).disconnect()
      }
    }

    fun failedRefreshSaysWhenThePricesAreFrom() {
      val context = portal()
      response(null) { _, _ ->
        assertEquals(CryptoLoad.Loaded(listOf(oldQuote), atMs = 1L, failed = true), CryptoFeed.load(context, coins))
      }
      response("""{"error":"Generated rate limit"}""") { _, _ ->
        assertEquals(CryptoLoad.Loaded(listOf(oldQuote), atMs = 1L, failed = true), CryptoFeed.load(context, coins))
      }
    }

    fun savedPricesInsideTheirTimeAreNoFailure() {
      val stamp = System.currentTimeMillis() - 60_000L
      val context = portal(stamp = stamp)
      response(null) { _, requests ->
        assertEquals(CryptoLoad.Loaded(listOf(oldQuote), atMs = stamp, failed = false), CryptoFeed.load(context, coins))
        assertTrue(requests.isEmpty())
      }
    }

    fun failureWithNothingSavedIsFailed() {
      val context = portal(body = null)
      response(null) { _, _ -> assertEquals(CryptoLoad.Failed, CryptoFeed.load(context, coins)) }
    }

    fun backOnlineTheNewPricesAreNotOld() {
      val context = portal()
      response(null) { _, _ -> CryptoFeed.load(context, coins) }
      response("""[{"id":"bitcoin","symbol":"btc","current_price":456.0}]""") { _, _ ->
        val load = CryptoFeed.load(context, coins) as CryptoLoad.Loaded
        assertEquals(456.0, load.quotes.single().usd, 0.0)
        assertEquals(false, load.failed)
        assertEquals(HttpCache.updatedAt(context, key), load.atMs)
      }
    }

    fun savedPricesFromAheadOfTheClockAreAskedForAgain() {
      val stamp = System.currentTimeMillis() + 60L * 60 * 1000
      val context = portal(stamp = stamp)
      response(null) { _, requests ->
        assertEquals(CryptoLoad.Loaded(listOf(oldQuote), atMs = stamp, failed = true), CryptoFeed.load(context, coins))
        assertEquals(1, requests.size)
      }
    }
  }

}

/** Separate process keeps the one-shot URL factory out of the Gradle worker and other tests. */
object CryptoCachePublicationProcess {
  var connection: HttpURLConnection? = null
  var requests: MutableList<String> = mutableListOf()
  /** Every generated Portal's files; removed at the end. */
  val folder: java.io.File = java.nio.file.Files.createTempDirectory("crypto-cache-portals-").toFile()

  @JvmStatic fun main(args: Array<String>) {
    URL.setURLStreamHandlerFactory { protocol ->
      if (protocol != "https") null else object : URLStreamHandler() {
        override fun openConnection(url: URL): java.net.URLConnection {
          check(url.toString().startsWith(
              "https://api.coingecko.com/api/v3/coins/markets?vs_currency=usd&ids=bitcoin&"))
          requests.add(url.toString())
          return checkNotNull(connection) { "No generated transport admitted" }
        }
      }
    }
    val cases = CryptoCachePublicationTest.GeneratedCases()
    val names = listOf(
        "html200PreservesPriorPricesAndOfflineFallback",
        "truncated200PreservesPriorPricesAndOfflineFallback",
        "object200PreservesPriorPricesAndOfflineFallback",
        "emptyBody200PreservesPriorPricesAndOfflineFallback",
        "firstInvalidResponseDoesNotPublishValueOrTimestamp",
        "validReplacementPublishesAndRetainsConfiguredLabels",
        "validEmptyArrayReplacesOldPrices",
        "validArrayOmittingConfiguredCoinReplacesOldPrices",
        "freshCacheSkipsTransportAndPublication",
        "ordinaryOfflineFetchPreservesExpiredCache",
        "failedRefreshSaysWhenThePricesAreFrom",
        "savedPricesInsideTheirTimeAreNoFailure",
        "failureWithNothingSavedIsFailed",
        "backOnlineTheNewPricesAreNotOld",
        "savedPricesFromAheadOfTheClockAreAskedForAgain")
    var failures = 0
    names.forEach { name ->
      try {
        cases.javaClass.getMethod(name).invoke(cases)
        System.out.println("CRYPTO_CASE $name PASS")
      } catch (error: java.lang.reflect.InvocationTargetException) {
        failures++
        System.out.println("CRYPTO_CASE $name FAIL")
        error.cause!!.printStackTrace(System.out)
      }
    }
    System.out.println("CRYPTO_CASES tests=${names.size} failures=$failures")
    folder.deleteRecursively()
    kotlin.system.exitProcess(if (failures == 0) 0 else 1)
  }
}
