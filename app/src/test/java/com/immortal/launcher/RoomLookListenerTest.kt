/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoomLookFixtures.BUTTON
import com.immortal.launcher.RoomLookFixtures.USER
import com.immortal.launcher.RoomLookFixtures.at
import com.immortal.launcher.RoomLookFixtures.fine
import com.immortal.launcher.RoomLookFixtures.person
import com.immortal.launcher.RoomLookFixtures.repository
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The listener against a local Home Assistant: whose press counts, which ones are old, and that it always ends. */
class RoomLookListenerTest {
  private val ha = RoomLookFakeHa()
  private val logs = CopyOnWriteArrayList<String>()
  private val events = CopyOnWriteArrayList<String>()
  private val started = CopyOnWriteArrayList<Closeable>()
  @Volatile private var allowed = true
  @Volatile private var url = ha.base
  @Volatile private var token = RoomLookFakeHa.TOKEN
  private val pairing = checkNotNull(RoomLookPairing.of(RoomLookTarget.of(ha.base, RoomLookFixtures.HOOK), USER,
      checkNotNull(RoomLookPairing.mark(ha.base, RoomLookFakeHa.TOKEN)), BUTTON))

  @After fun stop() {
    started.forEach { it.close() }
    ha.close()
  }

  private val presses: Int get() = events.count { it == "press" }
  private val ready: Int get() = events.count { it == "ready" }

  private fun listener(trusted: Boolean = true, setupMs: Long = 5_000L, retryMs: Long = 20L, stillAllowed: () -> Boolean = { allowed },
                       onGiveUp: () -> Unit = {}): RoomLookListener {
    val client = if (trusted) RoomLookCertificate.local.trusting else OkHttpClient()
    return RoomLookListener({ RoomLookLine.of(pairing, url, token) }, stillAllowed, { events += "press" }, { events += "ready" },
        { events += "gave up"; onGiveUp() }, RoomLookHa(client, setupMs), RoomLookListener.Times(setupMs, checkMs = 50L, retryMs = { retryMs }),
        { logs += it }).also { started += it }
  }

  private fun eventually(what: String, met: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (!met()) {
      assertTrue("$what: $events ${ha.seen} $logs", System.nanoTime() < end)
      Thread.sleep(5)
    }
  }

  private fun listening(): RoomLookListener = listener().start().also { eventually("ready") { ready == 1 } }

  /** Exactly [count], also after a wrong one had time to come. */
  private fun assertPresses(count: Int) {
    eventually("$count presses") { presses >= count }
    Thread.sleep(100)
    assertEquals(count, presses)
  }

  private fun time(second: Int) = "2026-06-15T12:00:%02d.123456+00:00".format(second)

  // --- whose press ----------------------------------------------------------------------------------

  @Test fun onlyThePairedPersonsOwnPressCounts() {
    listening()
    ha.press(time(1), user = "d".repeat(32))
    ha.press(time(2), user = null) // an automation
    ha.press(time(3), user = null, parent = "p") // one set off by another event
    ha.press(time(4), USER, parent = "p")
    ha.press("unavailable", USER)
    ha.press(time(5), USER) // back again: nobody pressed
    ha.press(time(6), USER)
    assertPresses(1)
  }

  @Test fun aTokenThatIsNoAdministratorsWorksToo() {
    ha.admin = false
    listening()
    ha.press(time(1), user = null)
    ha.press(time(2), USER)
    assertPresses(1)
    assertTrue("subscribe_events" in ha.seen)
  }

  // --- old presses ----------------------------------------------------------------------------------

  @Test fun aPressFromBeforeTheSubscriptionIsOld() {
    ha.state = time(5)
    listening()
    ha.tell(time(4), USER)
    ha.tell(time(5), USER)
    ha.press(time(6), USER)
    ha.tell(time(6), USER) // told twice
    ha.press(time(7), USER)
    assertPresses(2)
  }

  @Test fun aReconnectReplaysNothing() {
    listening()
    ha.press(time(1), USER)
    eventually("the press") { presses == 1 }
    ha.dropEveryone()
    ha.state = time(2) // pressed while nobody listened
    eventually("connected again") { ready == 2 }
    ha.tell(time(1), USER)
    ha.tell(time(2), USER)
    ha.press(time(3), USER)
    assertPresses(2)
  }

  // --- it ends --------------------------------------------------------------------------------------

  @Test fun closingLeavesNoSocketThreadOrTimer() {
    val listener = listening()
    listener.close()
    listener.close()
    eventually("the socket is gone") { ha.open == 0 }
    eventually("the thread is gone") { Thread.getAllStackTraces().keys.none { it.name == RoomLookListener.THREAD && it.isAlive } }
    val connects = ha.connects
    Thread.sleep(150)
    assertEquals("no reconnect", connects, ha.connects)
    assertFalse("closed on purpose", "gave up" in events)
  }

  @Test fun thePermissionEndingEndsIt() {
    listening()
    allowed = false
    eventually("gave up") { "gave up" in events }
    eventually("the socket is gone") { ha.open == 0 }
    assertEquals(1, ha.connects)
  }

  @Test fun notAllowedNeverConnects() {
    allowed = false
    listener().start()
    eventually("gave up") { "gave up" in events }
    assertTrue(ha.seen.isEmpty())
  }

  @Test fun anotherAddressOrTokenVoidsThePairing() {
    val changes = listOf<() -> Unit>({ url = "https://other.example" }, { url = ha.base; token = "another" })
    changes.forEach { change ->
      events.clear()
      url = ha.base
      token = RoomLookFakeHa.TOKEN
      val store = repository()
      val gate = RoomLookGate(store)
      val noon = at("12:00")
      fun facts() = fine.copy(haMark = RoomLookPairing.mark(url, token))
      assertNull(gate.pair(pairing, person))
      assertNull(gate.allow(RoomLookTime.ONE_HOUR, noon, person, facts()))
      listener(stillAllowed = { gate.stillAllowed(noon, facts()) }, onGiveUp = gate::stop).start()
      eventually("ready") { ready == 1 }
      change()
      eventually("gave up") { "gave up" in events }
      assertNull("must be paired again", store.state.pairing)
      assertNull(gate.allowedUntil(noon, RoomLookFixtures.nights, RoomLookFixtures.zone))
    }
  }

  @Test fun aPlainHttpAddressIsNeverUsed() {
    url = ha.base.replace("https:", "http:")
    listener().start()
    eventually("gave up") { "gave up" in events }
    assertTrue(ha.seen.isEmpty())
    assertNull(RoomLookLine.of(pairing, url, token))
    assertNull(RoomLookLine.of(null, ha.base, token))
  }

  @Test fun aRefusedTokenIsNotTriedAgain() {
    val ha2 = RoomLookFakeHa(token = "newer").also { started += it }
    val mine = checkNotNull(RoomLookPairing.of(RoomLookTarget.of(ha2.base, RoomLookFixtures.HOOK), USER,
        checkNotNull(RoomLookPairing.mark(ha2.base, token)), BUTTON))
    RoomLookListener({ RoomLookLine.of(mine, ha2.base, token) }, { true }, {}, {}, { events += "gave up" },
        RoomLookHa(RoomLookCertificate.local.trusting), RoomLookListener.Times(retryMs = { 1L }), { logs += it }).also { started += it }.start()
    eventually("gave up") { "gave up" in events }
    assertEquals(1, ha2.connects)
  }

  @Test fun anUntrustedCertificateNeverGetsTheTokenAndTheTriesEnd() {
    listener(trusted = false, retryMs = 1L).start()
    eventually("gave up") { "gave up" in events }
    assertTrue("${ha.seen}", ha.seen.isEmpty())
    assertEquals(RoomLookListener.MAX_FAILURES, logs.count { it.startsWith("room picture listener dropped") })
  }

  @Test fun aSocketThatHangsIsReplaced() {
    listOf("upgrade", "auth", "state").forEach { where ->
      events.clear()
      ha.silent = setOf(where)
      val before = ha.connects
      val listener = listener(setupMs = 1_000L).start()
      eventually("$where: a second try") { ha.connects >= before + 2 }
      assertEquals(where, 0, ready)
      ha.silent = emptySet()
      eventually("$where: works again") { ready > 0 }
      listener.close()
    }
  }

  @Test fun closingDoesNotWaitForAHangingAnswer() {
    ha.silent = setOf("state")
    val listener = listener().start()
    eventually("reading the button") { "GET /api/states/$BUTTON" in ha.seen }
    val began = System.nanoTime()
    listener.close()
    assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < 1_000)
    eventually("the socket is gone") { ha.open == 0 }
  }

  @Test fun aCheckThatFailsEndsIt() {
    listener(stillAllowed = { error("broken") }).start()
    eventually("gave up") { "gave up" in events }
    assertTrue(ha.seen.isEmpty())
  }

  @Test fun theLogHoldsCodesOnly() {
    listening()
    ha.dropEveryone()
    eventually("again") { ready == 2 }
    allowed = false
    eventually("gave up") { "gave up" in events }
    assertTrue("$logs", logs.isNotEmpty() && logs.all { Regex("room picture listener (ready|off: \\w+|dropped: \\w+)").matches(it) })
    val shown = "$logs ${RoomLookLine.of(pairing, url, token)}"
    listOf(RoomLookCertificate.HOST, token, USER, BUTTON).forEach { assertFalse(it, it in shown) }
  }

  // --- the pieces -----------------------------------------------------------------------------------

  @Test fun onlyOneListensAtATime() {
    var open = 0
    val watch = RoomLookWatch { open++; Closeable { open-- } }
    assertFalse(watch.on)
    watch.stop()
    watch.start()
    watch.start()
    assertEquals(1, open)
    assertTrue(watch.on)
    repeat(2) { watch.stop() }
    assertEquals(0, open)
    assertFalse(watch.on)
  }

  @Test fun aPressNeedsBothStatesAndAContext() {
    val presses = RoomLookPresses(USER)
    fun state(at: String) = JSONObject().put("state", at)
    val context = JSONObject().put("user_id", USER)
    assertFalse(presses.accepts(state("unknown"), null))
    assertFalse(presses.accepts(null, state(time(1)).put("context", context)))
    assertFalse(presses.accepts(state(time(1)), state(time(2))))
    assertFalse(presses.accepts(state(time(2)), state("unknown").put("context", context)))
    assertTrue(presses.accepts(state(time(2)), state(time(3)).put("context", context)))
    presses.seen("unavailable")
    presses.seen(time(1)) // an older reading doesn't open the door again
    assertFalse(presses.accepts(state(time(1)), state(time(3)).put("context", context)))
  }

  @Test fun theGateSaysWhenThePermissionIsOver() {
    val noon = at("12:00")
    var ended = 0
    val gate = RoomLookGate(repository()) { ended++ }
    assertFalse(gate.stillAllowed(noon, fine))
    assertNull(gate.pair(RoomLookFixtures.pairing, person))
    assertNull(gate.allow(RoomLookTime.ONE_HOUR, noon, person, fine))
    assertTrue(gate.stillAllowed(noon, fine))
    assertTrue("a call doesn't end it", gate.stillAllowed(noon, fine.copy(inCall = true, inFront = false)))
    assertFalse(gate.stillAllowed(at("13:00", upMs = RoomLookFixtures.UP + RoomLookLimits.HOUR_MS), fine))
    assertEquals(1, ended)
  }
}
