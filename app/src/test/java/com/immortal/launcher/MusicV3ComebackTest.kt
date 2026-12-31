/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.youtube.YtLoaded
import com.immortal.launcher.youtube.YtProblem
import com.immortal.launcher.youtube.YtResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

private typealias Answer = YtResult<YtLoaded<List<String>>>

/** The music page keeps its promise: what was offline is read again once when the network is back. */
class MusicV3ComebackTest {
  private val offline: Answer = YtResult.Offline
  private val failed: Answer = YtResult.Failed(500, YtProblem.SERVER)
  private val list: Answer = YtResult.Ok(YtLoaded(listOf("Road trip"), 1L, isRefreshing = false))
  private val cached: Answer = YtResult.Ok(YtLoaded(listOf("Road trip"), 1L, isRefreshing = true))

  /** One library list on a network that only the test moves. */
  private class Rig {
    val returns = MutableStateFlow(0)
    var connected = true
    /** Completed = the network has settled at once. */
    var settled = CompletableDeferred(Unit)
    var reads = 0
    val shown = mutableListOf<Answer?>()

    suspend fun idle() = repeat(20) { yield() }
    suspend fun networkReturns() { returns.value++; idle() }
  }

  /** [answers]: what each read says, one after the other; the last one again and again. */
  private fun library(vararg answers: List<Answer>, during: (read: Int, rig: Rig) -> Unit = { _, _ -> }, test: suspend Rig.() -> Unit): Unit =
      runBlocking {
        val rig = Rig()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
          MusicV3Comeback.keepLibrary(rig.returns, { rig.connected }, wait = { rig.settled.await() },
              flow = {
                rig.reads++
                during(rig.reads, rig)
                answers.getOrElse(rig.reads - 1) { answers.last() }.asFlow()
              }, show = { rig.shown += it })
        }
        rig.idle()
        rig.test()
        job.cancel()
      }

  @Test fun anOfflineListComesWithTheNetworkAndThenRests() = library(listOf(offline), listOf(list)) {
    assertEquals(1, reads)
    networkReturns()
    assertEquals(2, reads)
    assertEquals("the sentence stays until the answer, without a spinner", listOf(null, offline, list), shown)
    networkReturns()
    assertEquals("a list that is showing isn't read again", 2, reads)
  }

  @Test fun aListFromTheCacheIsNotReadAgain() = library(listOf(cached, offline)) {
    networkReturns()
    assertEquals(1, reads)
    assertEquals(list, shown.last())
  }

  @Test fun nothingIsAskedWithoutAReturn() = library(listOf(offline)) {
    idle()
    assertEquals(1, reads)
  }

  @Test fun oneReturnThatCountsTwiceIsOneTry() = library(listOf(offline)) {
    connected = false
    networkReturns() // Wi-Fi is up, the internet behind it not checked yet
    assertEquals(1, reads)
    connected = true
    networkReturns()
    assertEquals(2, reads)
    networkReturns()
    assertEquals("still offline: the next return is a new try", 3, reads)
  }

  @Test fun twoCountsCloseTogetherAreOneTry() = library(listOf(offline)) {
    settled = CompletableDeferred()
    networkReturns()
    networkReturns()
    assertEquals(1, reads)
    settled.complete(Unit)
    idle()
    assertEquals(2, reads)
  }

  @Test fun aReturnDuringTheReadIsNotMissed() =
      library(listOf(offline), listOf(list), during = { read, rig -> if (read == 1) rig.returns.value++ }) {
        assertEquals(2, reads)
        assertEquals(list, shown.last())
      }

  @Test fun onlyOfflineWaitsForTheNetwork() {
    listOf(failed, YtResult.Resting, YtResult.NeedsSignIn).forEach { answer ->
      library(listOf(answer)) {
        networkReturns()
        assertEquals("$answer", 1, reads)
      }
    }
  }
}
