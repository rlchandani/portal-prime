/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Test

/** Call everyone follows the network while its sheet is open, and greets the other rooms when it is back. */
class DinnerOnlineTest {
  /** What the sheet showed after each question, and the times of the questions and the greetings. */
  private data class Seen(val offline: List<Boolean>, val askedAt: List<Long>, val greetedAt: List<Long>)

  /** Answers one question after the other with [online], on a clock that only the waits move. */
  private fun watch(vararg online: Boolean): Seen = runBlocking {
    var now = 0L
    val offline = mutableListOf<Boolean>()
    val askedAt = mutableListOf<Long>()
    val greetedAt = mutableListOf<Long>()
    lateinit var state: DinnerOnline
    state = DinnerOnline(
        ask = {
          if (askedAt.size == online.size) awaitCancellation()
          askedAt += now
          online[askedAt.size - 1]
        },
        greet = { greetedAt += now },
        wait = { ms -> offline += state.offline.value; now += ms },
        io = EmptyCoroutineContext)
    val job = launch(start = CoroutineStart.UNDISPATCHED) { state.watch() }
    job.cancelAndJoin()
    Seen(offline.toList(), askedAt.toList(), greetedAt.toList())
  }

  private val step = DinnerOnline.EVERY_MS

  @Test fun openedWithoutWifiItWakesUpAndGreetsTwiceWhenWifiIsBack() {
    val seen = watch(false, false, true, true, true)
    assertEquals(listOf(true, true, false, false, false), seen.offline)
    assertEquals(listOf(2 * step, 3 * step), seen.greetedAt)
  }

  @Test fun losingWifiSwitchesItOffAndEveryReturnGreetsAgain() {
    val seen = watch(true, false, true, true, false, true, true)
    assertEquals(listOf(false, true, false, false, true, false, false), seen.offline)
    assertEquals(listOf(0L, 2 * step, 3 * step, 5 * step, 6 * step), seen.greetedAt)
  }

  @Test fun wifiLostBeforeTheSecondGreetingDropsItAndTheNextReturnGetsItsOwnTwo() {
    val seen = watch(true, false, true, false, false, true, true, true)
    assertEquals(listOf(0L, 2 * step, 5 * step, 6 * step), seen.greetedAt)
  }

  @Test fun whileNothingChangesItAsksEveryFewSecondsButGreetsOnlyOnOpening() {
    val seen = watch(true, true, true)
    assertEquals(listOf(0L, step, 2 * step), seen.askedAt)
    assertEquals(listOf(0L), seen.greetedAt)
  }

  @Test fun beforeTheFirstAnswerNothingLooksOffline() {
    assertFalse(DinnerOnline(ask = { false }, greet = {}).offline.value)
  }

  @Test fun closingTheSheetEndsTheAsking() = runBlocking {
    val ticks = Channel<Unit>(Channel.UNLIMITED)
    var asked = 0
    val state = DinnerOnline(ask = { asked++; true }, greet = {}, wait = { ticks.receive() }, io = EmptyCoroutineContext)
    val job = launch(start = CoroutineStart.UNDISPATCHED) { state.watch() }
    ticks.send(Unit)
    yield()
    assertEquals(2, asked)
    job.cancelAndJoin()
    ticks.send(Unit)
    yield()
    assertEquals(2, asked)
  }

  @Test fun watchingAgainAfterAPauseKeepsWhatItKnew() = runBlocking {
    var greeted = 0
    val state = DinnerOnline(ask = { true }, greet = { greeted++ }, wait = { awaitCancellation() }, io = EmptyCoroutineContext)
    repeat(2) { launch(start = CoroutineStart.UNDISPATCHED) { state.watch() }.cancelAndJoin() }
    assertEquals(1, greeted)
  }

  @Test fun askingAndGreetingStayOffTheCallersThread() = runBlocking {
    val caller = Thread.currentThread()
    val asker = CompletableDeferred<Thread>()
    val greeter = CompletableDeferred<Thread>()
    val state = DinnerOnline(ask = { asker.complete(Thread.currentThread()); true },
        greet = { greeter.complete(Thread.currentThread()) })
    val job = launch { state.watch() }
    try {
      assertNotSame(caller, withTimeout(3_000) { asker.await() })
      assertNotSame(caller, withTimeout(3_000) { greeter.await() })
    } finally {
      job.cancelAndJoin()
    }
  }
}
