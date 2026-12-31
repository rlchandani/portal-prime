/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.youtube

import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

/** What [YouTubeMusicLibrary.playable] remembers of YouTube's answers, for how long and for whom. The server is a fake. */
class YtPlayableMemoryTest {
  private class Server : YtHttpTransport {
    /** The video ids of each request that arrived. */
    val asked = mutableListOf<List<String>>()
    var blocked = emptySet<String>()
    var missing = emptySet<String>()
    /** The request with this video fails. */
    var broken: String? = null
    var offline = false
    /** Answers about videos wait for it. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun execute(request: YtHttpRequest): YtHttpResponse {
      if (offline) throw IOException("unreachable")
      return when {
        request.url.startsWith(YtEndpoints.TOKEN) -> ok(tokenGrant("AT", "RT-A"))
        request.url.startsWith(YtEndpoints.DEVICE_CODE) -> ok("""{"device_code":"D","user_code":"ABCD",
            "verification_url":"https://www.google.com/device","expires_in":600,"interval":5}""")
        request.url.contains("/channels") -> ok(channelIdentity("UC-A", "A"))
        request.url.contains("/videos") -> videos(request.param("id").orEmpty().split(','))
        else -> ok("{}")
      }
    }

    private suspend fun videos(ids: List<String>): YtHttpResponse {
      asked.add(ids)
      gate?.await()
      if (ids.any { it == broken }) return YtHttpResponse(503, "x")
      return ok((ids - missing).joinToString(",", """{"items":[""", "]}") {
        """{"id":"$it","contentDetails":{"duration":"PT1M"},"status":{"embeddable":${it !in blocked}}}"""
      })
    }
  }

  private val clock = FakeClock()

  private fun library(server: Server, online: suspend () -> Boolean = { true }) = YouTubeMusicLibrary(
      client = testClient, transport = server,
      secureStore = MemorySecureStore(storedAccounts("UC-A" to "RT-A", "UC-B" to "RT-B")),
      cacheStore = MemoryCacheStore(), clock = clock, delay = clock::delay,
      io = EmptyCoroutineContext, online = online)

  private fun songs(count: Int, prefix: String = "s") = (0 until count).map { YtTrack("$prefix$it", "Song $it", "x", null) }

  @Test fun theSecondTapInAnHourSendsNothingAndAnswersTheSame() = runBlocking {
    val server = Server().apply {
      blocked = setOf("s3")
      missing = setOf("s7")
    }
    val lib = library(server)
    val list = songs(60)
    val answer = lib.playable(list)
    assertEquals(58, (answer as YtResult.Ok).value.size)
    assertEquals(2, server.asked.size)
    assertEquals(answer, lib.playable(list))
    assertEquals("Blocked and missing songs are remembered too", 2, server.asked.size)

    lib.playable(list.take(1) + songs(2, "new"))
    assertEquals("Only what isn't known is asked", listOf("new0", "new1"), server.asked.last())
  }

  @Test fun afterAnHourOrWithTheClockSetBackItAsksAgain() = runBlocking {
    val server = Server()
    val lib = library(server)
    lib.playable(songs(1))
    clock.now += 60 * 60_000L - 1
    lib.playable(songs(1))
    assertEquals(1, server.asked.size)
    clock.now += 1
    lib.playable(songs(1))
    assertEquals(2, server.asked.size)
    clock.now -= 1
    lib.playable(songs(1))
    assertEquals(3, server.asked.size)
  }

  @Test fun withoutInternetItSaysSoAlsoWhenItRemembersEverySong() = runBlocking {
    val server = Server()
    var online = true
    val lib = library(server, online = { online })
    val first = lib.playable(songs(10))
    online = false
    server.offline = true
    assertEquals(YtResult.Offline, lib.playable(songs(10)))
    server.offline = false
    assertEquals("Not known to be online, but YouTube answers", first, lib.playable(songs(10)))
    assertEquals(2, server.asked.size)
  }

  @Test fun aFailedListIsNotRemembered() = runBlocking {
    val server = Server().apply { broken = "s50" }
    val lib = library(server)
    assertEquals(YtResult.Failed(503, YtProblem.SERVER), lib.playable(songs(100)))
    val before = server.asked.size
    server.broken = null
    assertEquals(100, (lib.playable(songs(100)) as YtResult.Ok).value.size)
    assertEquals("Both parts are asked again", 2, server.asked.size - before)
  }

  @Test fun eachAccountIsAskedForItself() = runBlocking {
    val server = Server()
    val lib = library(server)
    lib.playable(songs(1))
    lib.switchAccount("UC-B")
    lib.playable(songs(1))
    assertEquals(2, server.asked.size)
    lib.switchAccount("UC-A")
    lib.playable(songs(1))
    assertEquals(2, server.asked.size)
  }

  @Test fun signingOutForgetsThem() = runBlocking {
    val server = Server()
    val lib = library(server)
    lib.playable(songs(1))
    signOutAndIn(lib)
    lib.playable(songs(1))
    assertEquals(2, server.asked.size)
  }

  @Test fun anAnswerAfterTheSignOutIsNotKept() = runBlocking {
    val server = Server()
    val gate = CompletableDeferred<Unit>()
    server.gate = gate
    val lib = library(server)
    val late = async { lib.playable(songs(1)) }
    while (server.asked.isEmpty()) yield()
    lib.signOut("UC-A")
    gate.complete(Unit)
    late.await()
    lib.signIn()
    assertEquals("UC-A", lib.activeAccount.value?.id)
    lib.playable(songs(1))
    assertEquals(2, server.asked.size)
  }

  private suspend fun signOutAndIn(lib: YouTubeMusicLibrary) {
    lib.signOut("UC-A")
    lib.signIn()
    assertEquals("UC-A", lib.activeAccount.value?.id)
  }
}
