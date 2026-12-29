/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import com.immortal.launcher.AlpacaClient.StockAnswer
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** A failed request, refused keys and an answer without prices are three different things. */
class AlpacaStockAnswerTest {
  private val body = """{"AAPL":{"latestTrade":{"p":190.5},"prevDailyBar":{"c":188}}}"""

  private fun answer(code: Int, body: String?): StockAnswer =
      Mockito.mockStatic(Log::class.java).use { AlpacaClient.stockAnswer(Http.Outcome(code, body), listOf("AAPL")) }

  private fun prefs(vararg saved: Pair<String, String>): ScreensaverTestPrefs {
    val prefs = ScreensaverTestPrefs(mapOf(*saved))
    Mockito.`when`(prefs.context.getSharedPreferences("immortal_alpaca", Context.MODE_PRIVATE)).thenReturn(prefs)
    return prefs
  }

  @Test fun pricesAreRead() {
    val quotes = (answer(200, body) as StockAnswer.Quotes).quotes
    assertEquals(listOf("AAPL" to 190.5), quotes.map { it.symbol to it.last })
  }

  @Test fun anAnswerWithoutPricesIsNotAFailure() {
    assertEquals(StockAnswer.Quotes(emptyList()), answer(200, "{}"))
    assertEquals(StockAnswer.Quotes(emptyList()), answer(200, """{"AAPL":null}"""))
  }

  @Test fun noAnswerAndServerErrorsAreFailures() {
    for (code in listOf(Http.NO_RESPONSE, 400, 429, 500, 503)) assertEquals("HTTP $code", StockAnswer.Failed, answer(code, null))
  }

  @Test fun aPageThatIsNotJsonIsAFailure() {
    for (page in listOf("", "nope", "<html>Sign in to this Wi-Fi</html>")) assertEquals(page, StockAnswer.Failed, answer(200, page))
  }

  @Test fun keysThatAlpacaDoesNotAcceptAreRefused() {
    assertEquals(StockAnswer.Refused, answer(401, null))
    assertEquals(StockAnswer.Refused, answer(403, null))
  }

  @Test fun withoutKeysOrTickersNothingIsAskedFor() {
    val none = prefs()
    assertEquals(StockAnswer.Refused, AlpacaClient.readStockQuotes(none.context, listOf("AAPL")))
    assertEquals(StockAnswer.Quotes(emptyList()), AlpacaClient.readStockQuotes(none.context, emptyList()))
    assertTrue(AlpacaClient.fetchStockQuotes(none.context, listOf("AAPL")).isEmpty())
  }

  @Test fun theRevisionMovesOnlyWhenAKeyChanges() {
    val prefs = prefs("key_id" to "generated-id", "key_secret" to "generated-secret")
    val before = AlpacaConfig.revision
    AlpacaConfig.setCredentials(prefs.context, " generated-id ", "generated-secret")
    assertEquals("saving the same keys again", before, AlpacaConfig.revision)
    AlpacaConfig.setCredentials(prefs.context, "generated-id", "another-secret")
    val changed = AlpacaConfig.revision
    assertNotEquals(before, changed)
    AlpacaConfig.setCredentials(prefs.context, "", "")
    assertNotEquals("removing the keys", changed, AlpacaConfig.revision)
  }

  @Test fun theHttpStatusReachesTheCaller() {
    assertEquals(Http.Outcome(200, "{}"), served("200 OK"))
    assertEquals(Http.Outcome<String>(403, null), served("403 Forbidden"))
  }

  @Test fun theServersTextIsLoggedOnlyForARequestWithoutAKey() {
    fun logged(headers: Map<String, String>) =
        mutableListOf<String>().also { served("403 Forbidden", headers, it) }.map { it.substringAfter("-> ") }
    assertEquals(listOf("HTTP 403"), logged(mapOf("APCA-API-SECRET-KEY" to "generated-secret")))
    assertEquals(listOf("HTTP 403"), logged(mapOf("Accept" to "*/*", "Authorization" to "Bearer generated")))
    assertEquals(listOf("HTTP 403: {}"), logged(mapOf("Accept" to "*/*")))
    assertEquals(listOf("HTTP 403: {}"), logged(emptyMap()))
  }

  /** One GET answered by a server in this process; [lines] gets what was logged. */
  private fun served(
      status: String, headers: Map<String, String> = emptyMap(), lines: MutableList<String> = mutableListOf(),
  ): Http.Outcome<String> =
      ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
        server.soTimeout = 5_000
        val serving = thread(isDaemon = true) {
          server.accept().use { socket ->
            val request = socket.getInputStream().bufferedReader()
            while (!request.readLine().isNullOrEmpty()) Unit
            socket.getOutputStream().write(
                "HTTP/1.1 $status\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
          }
        }
        val outcome = Mockito.mockStatic(Log::class.java).use { log ->
          log.`when`<Int> { Log.w(Mockito.anyString(), Mockito.anyString()) }.thenAnswer { lines += it.getArgument<String>(1); 0 }
          Http.getForOutcome("http://127.0.0.1:${server.localPort}/generated", headers)
        }
        serving.join(5_000)
        outcome
      }
}
