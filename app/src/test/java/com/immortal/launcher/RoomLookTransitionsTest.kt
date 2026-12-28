/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoomLookFixtures.fine
import com.immortal.launcher.RoomLookFixtures.person
import com.immortal.launcher.RoomLookFixtures.plus
import java.io.IOException
import java.net.ConnectException
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The table in [RoomLookGate]'s comment, row by row, with the real gate, store and sender. Only the network is fake. */
class RoomLookTransitionsTest {
  private val noon = RoomLookFixtures.at("12:00")
  /** The clock and the Portal as the sender finds them. */
  @Volatile private var now = noon
  @Volatile private var facts = fine
  private val saved = RoomLookFixtures.MemoryStore()
  private val store = RoomLookFixtures.repository(saved)
  private val threads = Executors.newCachedThreadPool()
  private val later = ArrayDeque<() -> Unit>()

  /** "host kind" of every post, in order. */
  private val posts = CopyOnWriteArrayList<String>()
  /** Posts ("host kind") that never get an answer, and hosts that answer with an error. */
  private val silent = CopyOnWriteArrayList<String>()
  private val failing = CopyOnWriteArrayList<String>()
  private val unreachable = CopyOnWriteArrayList<String>()
  private val held = CountDownLatch(1)

  private val fakeHa = Interceptor { chain ->
    if (chain.call().isCanceled()) throw IOException("Canceled") // as OkHttp does before it connects
    val request = chain.request()
    if (request.url.host in unreachable) throw ConnectException("fixture")
    val body = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
    val post = "${request.url.host} ${if ("CARD" in body) "card" else "picture"}"
    posts += post
    if (post in silent) {
      held.countDown()
      while (!chain.call().isCanceled()) Thread.sleep(2)
      throw IOException("Canceled")
    }
    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (request.url.host in failing) 500 else 200)
        .message("fixture").body("".toResponseBody()).build()
  }

  private val sender = RoomLookSender(store, { _, task -> later.addLast(task) }, { jpeg("CARD") },
      OkHttpClient.Builder().addInterceptor(fakeHa).build(), pause = {}, log = {})
  private val gate = RoomLookGate(store, sender::cancelPicture)

  private val home = target("home.example")
  private val old = target("old.example")

  @After fun stopThreads() { threads.shutdownNow() }

  private fun target(host: String) = checkNotNull(RoomLookTarget.of("https://$host", RoomLookFixtures.HOOK))

  private fun jpeg(mark: String): ByteArray {
    fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    return b(0xFF, 0xD8, 0xFF, 0xDA, 0, 3, 1) + mark.toByteArray() + b(0xFF, 0xD9)
  }

  private fun pair(target: RoomLookTarget = home) =
      gate.pair(checkNotNull(RoomLookPairing.of(target, RoomLookFixtures.USER, RoomLookFixtures.mark,
          RoomLookFixtures.BUTTON)), person)

  private fun allow(now: RoomLookMoment = noon) = gate.allow(RoomLookTime.FOUR_HOURS, now, person, fine)

  private fun begin(now: RoomLookMoment = noon): RoomLookTicket {
    val start = gate.begin(now, fine)
    assertTrue("$start", start is RoomLookStart.Go)
    return (start as RoomLookStart.Go).ticket
  }

  private fun refused(now: RoomLookMoment = noon) = (gate.begin(now, fine) as? RoomLookStart.Refused)?.why

  private fun running(): RoomLookTicket {
    assertNull(pair())
    assertNull(allow())
    return begin()
  }

  private fun send(ticket: RoomLookTicket): RoomLookSent =
      sender.send(ticket, checkNotNull(RoomLookPicture.of(jpeg("ROOM")))) { gate.leftMs(ticket, now, facts) }.result

  /** Sends on another thread and returns once the picture is on its way and hangs there. */
  private fun hangingSend(ticket: RoomLookTicket): Future<RoomLookSent> {
    silent += "${ticket.target.url()?.host} picture"
    return threads.submit(Callable { send(ticket) }).also { assertTrue(held.await(10, TimeUnit.SECONDS)) }
  }

  private fun <T> Future<T>.soon(): T = get(10, TimeUnit.SECONDS)

  // --- idle, allowed, running -----------------------------------------------------------------------

  @Test fun idleToAllowedToRunningAndBack() {
    assertEquals(RoomLookRefusal.NOT_PAIRED, refused())
    assertNull(pair())
    assertEquals(RoomLookRefusal.NOT_ALLOWED, refused())
    assertNull(allow())
    val ticket = begin()
    assertNull(gate.check(ticket, noon, fine))
    gate.finished(ticket)
    assertEquals(RoomLookRefusal.NOT_RUNNING, gate.check(ticket, noon, fine))
    begin(noon.plus(RoomLookLimits.MINUTE_MS))
  }

  @Test fun aPermissionThatEndedWhileRunningLeavesIdle() {
    val ticket = running()
    gate.stop()
    gate.finished(ticket)
    assertEquals(RoomLookRefusal.NOT_ALLOWED, refused(noon.plus(RoomLookLimits.MINUTE_MS)))
  }

  // --- a request belongs to its permission and pairing ------------------------------------------------

  @Test fun revokedAndAllowedAgainBeforeThePostSendsNothing() {
    val ticket = running()
    gate.stop()
    assertNull(allow())
    assertEquals(RoomLookRefusal.REPLACED, gate.check(ticket, noon, fine))
    assertEquals(RoomLookSent.NOT_ALLOWED, send(ticket))
    assertTrue(posts.isEmpty())
    val next = noon.plus(RoomLookLimits.MINUTE_MS)
    assertEquals(RoomLookRefusal.ALREADY_RUNNING, refused(next))
    gate.finished(ticket)
    begin(next)
  }

  @Test fun revokedAndAllowedAgainDuringTheSendCancelsIt() {
    val ticket = running()
    val result = hangingSend(ticket)
    gate.stop()
    assertNull(allow())
    assertEquals(RoomLookSent.CANCELLED, result.soon())
    assertEquals("no second try under the new permission", listOf("home.example picture"), posts)
    assertEquals(listOf(home), store.state.owedCards)
  }

  @Test fun allowingAgainWithoutRevokingAlsoEndsTheOldRequest() {
    val result = hangingSend(running())
    assertNull(allow(noon.plus(1_000)))
    assertEquals(RoomLookSent.CANCELLED, result.soon())
  }

  @Test fun pairedAgainBeforeThePostSendsToNobody() {
    val ticket = running()
    assertNull(pair(old))
    assertNull(allow())
    assertEquals(RoomLookRefusal.REPLACED, gate.check(ticket, noon, fine))
    assertEquals(RoomLookSent.NOT_ALLOWED, send(ticket))
    assertTrue(posts.isEmpty())
  }

  @Test fun pairedAgainDuringTheSendCancelsItAndKeepsTheOldCard() {
    val result = hangingSend(running())
    assertNull(pair(old))
    assertNull(allow())
    assertEquals(RoomLookSent.CANCELLED, result.soon())
    later.removeFirst()()
    assertEquals(listOf("home.example picture", "home.example card"), posts)
    assertTrue(store.state.owedCards.isEmpty())
  }

  @Test fun aCallThatStartsDuringTheSendCancelsIt() {
    val result = hangingSend(running())
    facts = fine.copy(inCall = true) // nothing tells the gate: only asking again finds out
    assertEquals(RoomLookSent.CANCELLED, result.soon())
    assertEquals(listOf("home.example picture"), posts)
    assertEquals(listOf(home), store.state.owedCards)
  }

  @Test fun aCheckThatFailsDuringTheSendCancelsIt() {
    val ticket = running()
    silent += "home.example picture"
    var asked = 0
    val picture = checkNotNull(RoomLookPicture.of(jpeg("ROOM")))
    assertEquals(RoomLookSent.CANCELLED, sender.send(ticket, picture) { if (++asked == 1) 60_000L else error("broken") }.result)
  }

  @Test fun aPostGetsNoMoreTimeThanThePermissionHasLeft() {
    val ticket = running()
    now = noon.plus(4 * RoomLookLimits.HOUR_MS - 300L)
    assertEquals(300L, gate.leftMs(ticket, now, fine))
    silent += "home.example picture"
    val began = System.nanoTime()
    assertEquals(RoomLookSent.TIMEOUT, send(ticket))
    assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < RoomLookSender.TIMEOUT_MS)
  }

  @Test fun thePermissionEndingBetweenTheYesAndThePostStopsIt() {
    val ticket = running()
    val picture = checkNotNull(RoomLookPicture.of(jpeg("ROOM")))
    val result = sender.send(ticket, picture) { gate.leftMs(ticket, now, facts).also { gate.stop() } }.result
    assertEquals(RoomLookSent.CANCELLED, result)
    assertTrue("nothing left the Portal", posts.isEmpty())
    assertNull(picture.bytes())
  }

  @Test fun theTimeLeftEndsWithQuietHoursAndWithEitherClock() {
    assertNull(pair())
    val evening = RoomLookFixtures.at("21:00")
    assertNull(allow(evening))
    val ticket = begin(evening)
    assertEquals(RoomLookLimits.HOUR_MS, gate.leftMs(ticket, evening, fine))
    val earlier = fine.copy(quiet = RoomLookFixtures.nights.copy(startMin = 21 * 60 + 30))
    assertEquals(RoomLookLimits.HOUR_MS / 2, gate.leftMs(ticket, evening, earlier))
    val clockSetBack = evening.copy(wallMs = evening.wallMs - 60_000L, elapsedMs = evening.elapsedMs + 60_000L)
    assertEquals(RoomLookLimits.HOUR_MS - 60_000L, gate.leftMs(ticket, clockSetBack, fine))
    assertEquals(0L, gate.leftMs(ticket, evening, fine.copy(inCall = true)))
    gate.stop()
    assertEquals(0L, gate.leftMs(ticket, evening, fine))
  }

  // --- card owed --------------------------------------------------------------------------------------

  @Test fun aCardIsOwedUntilItWasSentWhateverThePermissionDoes() {
    val ticket = running()
    assertEquals(RoomLookSent.SENT, send(ticket))
    gate.stop()
    assertEquals(listOf(home), store.state.owedCards)
    failing += "home.example"
    later.removeFirst()()
    assertEquals(listOf(home), store.state.owedCards)
    failing.clear()
    later.removeFirst()()
    assertTrue(store.state.owedCards.isEmpty())
  }

  @Test fun aPictureThatNeverLeftKeepsTheCardOfTheOneBeforeIt() {
    val first = running()
    assertEquals(RoomLookSent.SENT, send(first))
    gate.finished(first)
    now = noon.plus(RoomLookLimits.MINUTE_MS)
    unreachable += "home.example"
    assertEquals(RoomLookSent.UNREACHABLE, send(begin(now)))
    assertEquals("the first picture is still up", listOf(home), store.state.owedCards)
    unreachable.clear()
    later.removeFirst()()
    assertEquals(listOf("home.example picture", "home.example card"), posts)
    assertTrue(store.state.owedCards.isEmpty())
  }

  // --- forgetting ---------------------------------------------------------------------------------------

  @Test fun whileForgettingEverythingElseRefuses() {
    val ticket = running()
    var allRefused = false
    val result = gate.forget { current ->
      assertEquals(home, current)
      assertEquals(RoomLookRefusal.FORGETTING, pair(old))
      assertEquals(RoomLookRefusal.FORGETTING, allow())
      assertEquals(RoomLookRefusal.FORGETTING, refused())
      assertEquals(RoomLookRefusal.FORGETTING, gate.check(ticket, noon, fine))
      assertEquals(RoomLookSent.NOT_ALLOWED, send(ticket))
      assertEquals(RoomLookForgotten.ALREADY_FORGETTING, gate.forget { error("not reached") })
      assertNotNull(store.state.pairing)
      allRefused = true // forget() catches a failed assertion above, so its absence shows here
    }
    assertTrue(allRefused)
    assertEquals(RoomLookForgotten.DONE, result)
    assertTrue(posts.isEmpty())
    assertEquals(RoomLookRefusal.NOT_PAIRED, refused())
    assertNull("released afterwards", pair())
  }

  @Test fun forgettingDuringASendCancelsItAndSendsItsCard() {
    val result = hangingSend(running())
    assertEquals(RoomLookForgotten.DONE, gate.forget { sender.lastCards(it) })
    assertEquals(RoomLookSent.CANCELLED, result.soon())
    assertEquals(listOf("home.example picture", "home.example card"), posts)
  }

  @Test fun theCurrentTargetGoesFirstAndADeadOneGetsOnlyItsShare() {
    store.oweCard(old)
    store.oweCard(home)
    assertNull(pair())
    silent += "old.example card"
    assertEquals(RoomLookForgotten.CARD_FAILED, gate.forget { sender.lastCards(it, 3_000L) })
    assertEquals("one try each", listOf("home.example card", "old.example card"), posts)
    assertEquals("erased all the same", RoomLookState(), store.state)
  }

  @Test fun aDeadCurrentTargetLeavesTheOthersTheirShare() {
    store.oweCard(old)
    store.oweCard(home)
    assertNull(pair())
    silent += "home.example card"
    var left: List<RoomLookTarget> = emptyList()
    gate.forget { sender.lastCards(it, 3_000L); left = store.state.owedCards }
    assertEquals(listOf(home), left)
  }

  @Test fun aCardAlreadyOnItsWayDoesNotHoldUpForgetting() {
    store.oweCard(old)
    store.oweCard(home)
    assertNull(pair())
    sender.sendOwedCards()
    silent += "old.example card"
    val task = later.removeFirst()
    val scheduled = threads.submit(Runnable { task() })
    assertTrue(held.await(10, TimeUnit.SECONDS))
    silent.clear()
    assertEquals(RoomLookForgotten.DONE, gate.forget { sender.lastCards(it) })
    scheduled.soon()
  }

  @Test fun aCardStillOwedAtTheEraseIsReported() {
    val ticket = running()
    assertEquals(RoomLookSent.SENT, send(ticket))
    assertEquals(RoomLookForgotten.CARD_FAILED, gate.forget { })
    posts.clear()
    later.removeFirst()()
    assertTrue("its secret is gone, so nothing is posted", posts.isEmpty())
  }

  @Test fun aFailedEraseKeepsTheOwedCardsScheduled() {
    val ticket = running()
    assertEquals(RoomLookSent.SENT, send(ticket))
    failing += "home.example"
    assertEquals(RoomLookForgotten.NOT_ERASED, gate.forget { sender.lastCards(it); saved.broken = true })
    assertNotNull(store.state.pairing)
    assertEquals("off all the same", RoomLookRefusal.NOT_ALLOWED, refused())
    assertEquals(listOf(home), store.state.owedCards)
    saved.broken = false
    failing.clear()
    later.removeFirst()()
    assertEquals("home.example card", posts.last())
    assertTrue(store.state.owedCards.isEmpty())
  }
}
