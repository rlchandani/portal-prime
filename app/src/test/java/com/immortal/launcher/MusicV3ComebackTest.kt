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

  private val saysOffline = MusicV3Load.Problem(MusicV3Load.OFFLINE)
  private val saysUnreachable = MusicV3Load.Problem(MusicV3Comeback.UNREACHABLE)
  private val songs = MusicV3Load.Ready(listOf("Road trip"))

  /** One library list on a network that only the test moves. */
  private class Rig {
    val returns = MutableStateFlow(0)
    val again = MutableStateFlow(0)
    var connected = true
    var network = false
    /** Completed = the network has settled at once. */
    var settled = CompletableDeferred(Unit)
    var reads = 0
    val shown = mutableListOf<MusicV3Load<List<String>>>()

    suspend fun idle() = repeat(100) { yield() }
    suspend fun networkReturns() { returns.value++; idle() }
  }

  /** [answers]: what each read says, one after the other; the last one again and again. */
  private fun library(vararg answers: List<Answer>, during: (read: Int, rig: Rig) -> Unit = { _, _ -> }, test: suspend Rig.() -> Unit): Unit =
      runBlocking {
        val rig = Rig()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
          MusicV3Comeback.keepLibrary(rig.returns, { rig.connected }, { rig.network }, rig.again, wait = { rig.settled.await() },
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
    assertEquals("the sentence stays until the answer, without a spinner", listOf(MusicV3Load.Loading, saysOffline, songs), shown)
    networkReturns()
    assertEquals("a list that is showing isn't read again", 2, reads)
  }

  @Test fun aListFromTheCacheIsNotReadAgain() = library(listOf(cached, offline)) {
    networkReturns()
    assertEquals(1, reads)
    assertEquals(songs, shown.last())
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
        assertEquals(songs, shown.last())
      }

  @Test fun tryAgainReadsOnlyWhatDidNotAnswer() {
    library(listOf(failed), listOf(list)) {
      again.value++
      idle()
      assertEquals("the spinner says that the tap did something", listOf(MusicV3Load.Loading, MusicV3Load.Problem(MusicV3Load.FAILED), MusicV3Load.Loading, songs), shown)
      again.value++
      idle()
      assertEquals(2, reads)
    }
  }

  @Test fun aNetworkWithoutYouTubeSaysSoAndATapReadsAgain() =
      library(listOf(offline), listOf(offline), listOf(list), during = { _, rig -> rig.network = true }) {
        assertEquals("never offline with a network", listOf(MusicV3Load.Loading, saysUnreachable), shown)
        idle()
        assertEquals("not by itself", 1, reads)
        again.value++
        idle()
        assertEquals(listOf(MusicV3Load.Loading, saysUnreachable, MusicV3Load.Loading, saysUnreachable), shown)
        networkReturns()
        assertEquals("a return still counts", 3, reads)
        assertEquals(songs, shown.last())
      }

  @Test fun wifiWithoutInternetIsNoLongerCalledOffline() = library(listOf(offline)) {
    assertEquals(saysOffline, shown.last())
    connected = false
    network = true
    networkReturns()
    assertEquals(1, reads)
    assertEquals(saysUnreachable, shown.last())
  }

  @Test fun onlyWithoutANetworkItIsOffline() {
    assertEquals(MusicV3Load.OFFLINE, MusicV3Comeback.notReached(network = false, offline = MusicV3Load.OFFLINE))
    assertEquals(MusicV3Comeback.UNREACHABLE, MusicV3Comeback.notReached(network = true, offline = MusicV3Load.OFFLINE))
  }

  @Test fun aTapForAnotherListIsNotSavedUp() =
      library(listOf(failed), during = { read, rig -> if (read == 1) rig.again.value++ }) {
        assertEquals(1, reads)
        again.value++
        idle()
        assertEquals(2, reads)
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

/** The Search tab repeats the last search once per return of the network, and only that one. */
class MusicV3SearchComebackTest {
  private val offline = MusicV3SearchState().searching("abba").answered("abba", YtResult.Offline, 40)

  private class Rig(start: MusicV3SearchState) {
    val returns = MutableStateFlow(0)
    val state = MutableStateFlow(start)
    val sent = MusicV3SearchSent()
    val runs = mutableListOf<String>()
    var connected = true

    suspend fun idle() = repeat(100) { yield() }
    suspend fun networkReturns() { returns.value++; idle() }
    suspend fun tab() = MusicV3Comeback.repeatSearch(state, sent, returns, { connected }, wait = {}) { runs += it }
  }

  private fun search(start: MusicV3SearchState, test: suspend Rig.() -> Unit): Unit = runBlocking {
    val rig = Rig(start)
    val job = launch(start = CoroutineStart.UNDISPATCHED) { rig.tab() }
    rig.idle()
    rig.test()
    job.cancel()
  }

  @Test fun theLastSearchIsRepeatedOncePerReturn() = search(offline) {
    assertEquals("not without a return", emptyList<String>(), runs)
    connected = false
    networkReturns()
    assertEquals("Wi-Fi without internet", emptyList<String>(), runs)
    connected = true
    networkReturns()
    idle()
    assertEquals(listOf("abba"), runs)
    networkReturns()
    assertEquals("still offline: once more", listOf("abba", "abba"), runs)
  }

  @Test fun shownSongsOrSomethingElseTypedAreLeftAlone() {
    listOf(offline.copy(query = "abba gold"), offline.copy(query = ""), offline.copy(outcome = MusicV3SearchOutcome.NoResults("abba")),
        offline.copy(outcome = MusicV3SearchOutcome.Failed), offline.copy(remaining = 0), MusicV3SearchState()).forEach { state ->
      search(state) {
        networkReturns()
        assertEquals("$state", emptyList<String>(), runs)
      }
    }
  }

  @Test fun whatWasTypedDuringTheReturnIsNotRepeatedLater() = search(offline.copy(query = "abba g")) {
    networkReturns()
    state.value = offline
    idle()
    assertEquals(emptyList<String>(), runs)
  }

  @Test fun aSearchThatWasOutDuringTheReturnIsRepeatedWhenItFails() = search(MusicV3SearchState().searching("abba")) {
    networkReturns()
    assertEquals(emptyList<String>(), runs)
    state.value = offline
    idle()
    assertEquals(listOf("abba"), runs)
  }

  @Test fun aSearchSentAfterTheReturnIsNotRepeatedForIt() = search(MusicV3SearchState().searching("abba")) {
    networkReturns()
    sent.at = returns.value
    state.value = offline
    idle()
    assertEquals(emptyList<String>(), runs)
  }

  @Test fun aReturnWhileAnotherTabWasOpenCountsOnceOnTheWayBack() = runBlocking {
    val rig = Rig(offline)
    rig.returns.value++
    repeat(3) {
      val visit = launch(start = CoroutineStart.UNDISPATCHED) { rig.tab() }
      rig.idle()
      visit.cancel()
    }
    assertEquals(listOf("abba"), rig.runs)
  }
}
