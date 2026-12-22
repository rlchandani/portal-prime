/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An engine that hangs must never keep "Hey Jarvis" paused or the music down. Real threads throughout. */
class AnnouncementSpeechTest {
  private val never = CountDownLatch(1)
  @After fun letGo() = never.countDown()

  /** Hangs for ever in the call named [hangsIn]; otherwise says everything at once. */
  private inner class Engine(private val hangsIn: String?, ready: (Boolean) -> Unit) : SpeechEngine {
    val calls = CopyOnWriteArrayList<String>()
    private var ended: (Boolean) -> Unit = {}
    init { at("create"); ready(true) }
    private fun at(call: String) { calls += call; if (call == hangsIn) never.await() }
    override fun chooseVoice() = at("chooseVoice")
    override fun useAttributes() = at("useAttributes")
    override fun listen(ended: (Boolean) -> Unit): Boolean { this.ended = ended; at("listen"); return true }
    override fun speak(text: String, volume: Float): Boolean { at("speak"); ended(true); return true }
    override fun shutdown() = at("shutdown")
  }

  private inner class Port(private val hangFirstIn: String?) : AnnouncementQueue.Port {
    val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r).apply { isDaemon = true } }
    val holds = AtomicInteger()
    val engines = AtomicInteger()
    override fun now() = System.nanoTime() / 1_000_000
    override fun refusal(): SpeakResult? = null
    override fun hold(): Closeable { holds.incrementAndGet(); return Closeable { holds.decrementAndGet() } }
    override fun later(delayMs: Long, block: () -> Unit) { worker.schedule(block, delayMs, TimeUnit.MILLISECONDS) }
    override fun speak(text: String, volume: Float, done: (Boolean) -> Unit): () -> Unit {
      val hang = hangFirstIn.takeIf { engines.getAndIncrement() == 0 }
      return AnnouncementSpeech({ ready -> Engine(hang, ready) }).say(text, volume) { ok -> worker.execute { done(ok) } }
    }
    fun <T> on(block: () -> T): T = worker.submit<T>(block).get(2, TimeUnit.SECONDS)
  }

  private fun eventually(what: String, check: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000
    while (!check()) {
      assertTrue(what, System.nanoTime() < deadline)
      Thread.sleep(10)
    }
  }

  @Test fun anEngineThatHangsInAnyCallLetsGoOfTheRoomAndTheNextOneSpeaks() {
    listOf("create", "chooseVoice", "useAttributes", "listen", "speak").forEach { call ->
      val port = Port(call)
      val queue = AnnouncementQueue(port, maxSpeechMs = 150)
      assertEquals(call, SpeakResult.QUEUED, port.on { queue.offer("a", 1f) })
      assertEquals("$call: a second message is taken while the first hangs", SpeakResult.QUEUED, port.on { queue.offer("b", 1f) })
      eventually("$call: still holding the room") { port.holds.get() == 0 }
      assertEquals("$call: a fresh engine", 2, port.engines.get())
      assertEquals(call, "spoken", port.on { queue.lastEnd })
    }
  }

  @Test fun anEngineThatHangsWhileClosingHasAlreadyLetGo() {
    val port = Port("shutdown")
    val queue = AnnouncementQueue(port, maxSpeechMs = 60_000)
    port.on { queue.offer("a", 1f) }
    eventually("still holding the room") { port.holds.get() == 0 }
    assertEquals("spoken", port.on { queue.lastEnd })
  }

  @Test fun aHangingCallIsKnownAndItsStopNeverBlocks() {
    var time = 0L
    val started = CountDownLatch(1)
    val speech = AnnouncementSpeech({ ready -> started.countDown(); Engine("create", ready) }, now = { time })
    val ends = CopyOnWriteArrayList<Boolean>()
    val stop = speech.say("a", 1f) { ends += it }
    assertTrue(started.await(5, TimeUnit.SECONDS))
    assertFalse(speech.stuck)
    time = AnnouncementSpeech.STUCK_MS
    assertTrue(speech.stuck)
    stop()
    stop()
    assertEquals(listOf(false), ends.toList())
  }

  @Test fun theGuardLetsGoEvenWhenEveryOtherThreadIsStuck() {
    val closed = CountDownLatch(1)
    val expired = CountDownLatch(1)
    val closes = AtomicInteger()
    val guard = HoldGuard(100, onExpired = { expired.countDown() }) { closes.incrementAndGet(); closed.countDown() }
    assertTrue(closed.await(5, TimeUnit.SECONDS))
    assertTrue(expired.await(5, TimeUnit.SECONDS))
    guard.close()
    guard.renew()
    Thread.sleep(200)
    assertEquals("closed once", 1, closes.get())
  }

  @Test fun aFinishedHoldNeverExpires() {
    val expired = AtomicInteger()
    HoldGuard(50, onExpired = { expired.incrementAndGet() }) {}.close()
    Thread.sleep(150)
    assertEquals(0, expired.get())
  }

  @Test fun aProbeThatHangsIsGivenUpOnAndNotPiledUp() {
    val asked = AtomicInteger()
    val hang = { asked.incrementAndGet(); never.await(); SpeechVoice(SpeechVoice.State.READY) }
    assertEquals(SpeechVoice.State.NOT_ANSWERING, SpeechVoice.bounded(50, hang).state)
    assertEquals(SpeechVoice.State.NOT_ANSWERING, SpeechVoice.bounded(50, hang).state)
    assertEquals("only one thread is lost", 1, asked.get())
    never.countDown()
    eventually("answers again") { SpeechVoice.bounded(1_000) { SpeechVoice(SpeechVoice.State.READY) }.state == SpeechVoice.State.READY }
  }
}
