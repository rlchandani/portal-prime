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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [YouTubeMusicLibrary.playable] on lists that need several requests, with a fake server that answers when told to. */
class YtPlayableTest {
  /** Requests to `/videos` wait here, numbered as they were sent; the token is answered at once. */
  private class HeldServer : YtHttpTransport {
    class Call(val ids: List<String>, val answer: CompletableDeferred<YtHttpResponse> = CompletableDeferred())

    val calls = mutableListOf<Call>()
    var tokens = 0
    var open = 0
    var mostOpen = 0

    override suspend fun execute(request: YtHttpRequest): YtHttpResponse {
      if (request.url.startsWith(YtEndpoints.TOKEN)) {
        tokens++
        return ok(tokenGrant("AT"))
      }
      val call = Call(request.param("id").orEmpty().split(','))
      calls += call
      open++
      mostOpen = maxOf(mostOpen, open)
      try {
        return call.answer.await()
      } finally {
        open--
      }
    }

    fun answer(index: Int) = calls[index].let { call -> call.answer.complete(ok(facts(call.ids))) }
  }

  private fun library(server: YtHttpTransport) = YouTubeMusicLibrary(
      client = testClient, transport = server,
      secureStore = MemorySecureStore(storedAccounts("UC-A" to "RT-A", "UC-B" to "RT-B")),
      cacheStore = MemoryCacheStore(), clock = FakeClock(), io = EmptyCoroutineContext)

  /** Lets everything run that can run without another answer. */
  private suspend fun settle() = repeat(50) { yield() }

  @Test fun anAnsweredListWritesOneLineOfNumbersAndAFailedOneNone() = runBlocking {
    val server = HeldServer()
    val lines = mutableListOf<String>()
    var now = 1_000L
    val lib = YouTubeMusicLibrary(client = testClient, transport = server,
        secureStore = MemorySecureStore(storedAccounts("UC-A" to "RT-A")), cacheStore = MemoryCacheStore(),
        clock = FakeClock(), io = EmptyCoroutineContext, elapsedMs = { now }, log = lines::add)
    val result = async { lib.playable(songs(120)) }
    settle()
    now += 210
    for (i in 0 until 3) server.answer(i)
    assertTrue(result.await() is YtResult.Ok)
    assertEquals(listOf("playlist_ready songs=120 requests=3 ms=210"), lines)

    val failed = async { lib.playable(songs(20)) }
    settle()
    server.calls.last().answer.complete(YtHttpResponse(500, "{}"))
    assertFalse(failed.await() is YtResult.Ok)
    assertEquals("only an answer counts", 1, lines.size)
  }

  @Test fun fourRequestsAreUnderWayAtOnceAndNeverMore() = runBlocking {
    val server = HeldServer()
    val lib = library(server)
    val result = async { lib.playable(songs(500)) }
    settle()
    assertEquals("The first four go out together", 4, server.calls.size)
    server.answer(2)
    settle()
    assertEquals("Each answer makes room for one more", 5, server.calls.size)
    for (i in 0 until 10) if (i != 2) {
      server.answer(i)
      settle()
    }
    assertEquals(500, (result.await() as YtResult.Ok).value.size)
    assertEquals(10, server.calls.size)
    assertEquals(4, server.mostOpen)
    assertEquals("One access token for all", 1, server.tokens)
  }

  @Test fun twoTapsTogetherStayWithinFourRequests() = runBlocking {
    val server = HeldServer()
    val lib = library(server)
    val taps = listOf(async { lib.playable(songs(200)) }, async { lib.playable(songs(200, "other")) })
    settle()
    assertEquals(4, server.calls.size)
    for (i in 0 until 8) {
      server.answer(i)
      settle()
    }
    taps.forEach { assertEquals(200, (it.await() as YtResult.Ok).value.size) }
    assertEquals(4, server.mostOpen)
  }

  @Test fun theOrderAndWhatIsLeftOutDontDependOnWhichAnswerComesFirst() = runBlocking {
    val server = HeldServer()
    val lib = library(server)
    val list = songs(120) + songs(1) // the first song is in the list twice
    val result = async { lib.playable(list) }
    settle()
    assertEquals(listOf(50, 50, 20), server.calls.map { it.ids.size })
    val blocked = setOf("s3", "s77")
    val missing = setOf("s60", "s119")
    for (i in listOf(2, 0, 1)) {
      val call = server.calls[i]
      call.answer.complete(ok(facts(call.ids - missing, blocked)))
      settle()
    }
    val expected = list.filter { it.videoId !in blocked + missing }.map { it.copy(durationMs = 60_000L) }
    assertEquals(YtResult.Ok(expected), result.await())
  }

  @Test fun oneFailedPartFailsTheListAndNothingMoreIsSent() = runBlocking {
    val server = HeldServer()
    val lib = library(server)
    val result = async { lib.playable(songs(500)) }
    settle()
    server.calls[2].answer.complete(YtHttpResponse(429, "{}"))
    settle()
    assertEquals("Nothing new after a failure", 4, server.calls.size)
    assertFalse("The parts before it decide which message is right", result.isCompleted)
    server.answer(0)
    server.answer(1)
    settle()
    assertTrue("The part after it isn't waited for", result.isCompleted)
    assertEquals(YtResult.Resting, result.await())
    assertEquals(4, server.calls.size)
    assertEquals("The request still under way is given up", 0, server.open)

    val again = async { lib.playable(songs(50)) }
    settle()
    server.answer(4)
    assertEquals("Its place is free again", 50, (again.await() as YtResult.Ok).value.size)
  }

  @Test fun ofTwoFailuresTheOneFirstInTheListIsTold() = runBlocking {
    val server = HeldServer()
    val lib = library(server)
    val result = async { lib.playable(songs(150)) }
    settle()
    server.calls[1].answer.complete(YtHttpResponse(503, "x"))
    settle()
    server.calls[0].answer.completeExceptionally(IOException("unreachable"))
    assertEquals(YtResult.Offline, result.await())
  }

  private companion object {
    fun songs(count: Int, prefix: String = "s") = (0 until count).map { YtTrack("$prefix$it", "Song $it", "x", null) }

    fun facts(ids: List<String>, blocked: Set<String> = emptySet()) = ids.joinToString(",", """{"items":[""", "]}") {
      """{"id":"$it","contentDetails":{"duration":"PT1M"},"status":{"embeddable":${it !in blocked}}}"""
    }
  }
}
