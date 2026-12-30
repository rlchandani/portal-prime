/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Portal's only server outlives a failed accept, a socket that closed and a port that is taken: over real sockets. */
class FleetHttpServerRecoveryTest {
  private val loopback = InetAddress.getByName("127.0.0.1")

  /** A listening socket on a free port whose first [failing] accepts fail. */
  private inner class Listener(failing: Int = 0) : ServerSocket(0, 8, loopback) {
    private val left = AtomicInteger(failing)
    override fun accept(): Socket =
        if (left.getAndDecrement() > 0) throw IOException("Too many open files") else super.accept()
  }

  private val opened = LinkedBlockingQueue<Listener>()
  private val log = CopyOnWriteArrayList<String>()

  private fun serverOn(acceptRetryMs: Long = 1_000L, open: () -> Listener) = FleetHttpServer(0,
      { FleetHttpServer.Response(200, "{}") }, { open().also(opened::add) }, { message, _ -> log += message }, acceptRetryMs)

  private fun nextOpened(): Listener = checkNotNull(opened.poll(10, TimeUnit.SECONDS)) { "not opened; log: $log" }

  private fun answers(listener: Listener): Boolean = Socket(loopback, listener.localPort).use { socket ->
    socket.soTimeout = 10_000
    socket.getOutputStream().write("GET /info HTTP/1.1\r\nHost: portal\r\n\r\n".toByteArray())
    socket.getInputStream().bufferedReader().readText().startsWith("HTTP/1.1 200 ")
  }

  private fun FleetHttpServer.use(block: () -> Unit) {
    try { block() } finally { stop() }
  }

  @Test fun aFailedAcceptDoesNotEndTheServer() {
    val server = serverOn { Listener(failing = 1) }
    server.use {
      server.start()
      assertTrue(answers(nextOpened()))
      assertTrue(log.toString(), "accept failed" in log)
      assertEquals("the socket was fine and stays", 0, opened.size)
    }
  }

  @Test fun aSocketThatOnlyFailsIsOpenedAnew() {
    val tries = AtomicInteger()
    val server = serverOn(acceptRetryMs = 1L) { Listener(failing = if (tries.incrementAndGet() == 1) Int.MAX_VALUE else 0) }
    server.use {
      server.start()
      val broken = nextOpened()
      assertTrue(answers(nextOpened()))
      assertTrue(broken.isClosed)
      assertEquals("logged once, not each time", 1, log.count { it == "accept failed" })
    }
  }

  @Test fun aSocketThatCannotEvenCloseDoesNotSpin() {
    val accepts = AtomicInteger()
    val pastTheLimit = CountDownLatch(FleetHttpServer.ACCEPT_FAILURES_TO_REOPEN + 5)
    val stuck = object : ServerSocket() {
      override fun accept(): Socket { accepts.incrementAndGet(); pastTheLimit.countDown(); throw IOException("broken") }
      override fun close() { throw IOException("broken") }
    }
    val server = FleetHttpServer(0, { FleetHttpServer.Response(200, "{}") }, { stuck }, { _, _ -> }, 20L)
    server.use {
      server.start()
      assertTrue(pastTheLimit.await(30, TimeUnit.SECONDS))
      val before = accepts.get()
      Thread.sleep(200)
      val more = accepts.get() - before
      assertTrue("$more tries in 200 ms", more <= 50)
    }
  }

  @Test fun aSocketThatRecoversBeforeThatIsKept() {
    val server = serverOn(acceptRetryMs = 1L) { Listener(failing = FleetHttpServer.ACCEPT_FAILURES_TO_REOPEN - 1) }
    server.use {
      server.start()
      assertTrue(answers(nextOpened()))
      assertEquals(0, opened.size)
    }
  }

  @Test fun aSocketThatClosedByItselfIsOpenedAgain() {
    val server = serverOn { Listener() }
    server.use {
      server.start()
      val first = nextOpened()
      assertTrue(answers(first))
      first.close()
      assertTrue(answers(nextOpened()))
    }
  }

  @Test fun aFailedStartIsTriedAgain() {
    val tries = AtomicInteger()
    val server = serverOn { if (tries.incrementAndGet() == 1) throw BindException("Address already in use") else Listener() }
    server.use {
      server.start()
      assertTrue(answers(nextOpened()))
      assertEquals(2, tries.get())
    }
  }

  @Test fun triesGetCalmer() =
      assertEquals(listOf(1_000L, 5_000L, 30_000L, 60_000L, 60_000L), (0..4).map { FleetHttpServer.startRetryMs(it) })

  @Test fun stoppingEndsAWaitAtOnceAndForGood() {
    val tries = AtomicInteger()
    val secondTry = CountDownLatch(2)
    val server = serverOn { tries.incrementAndGet(); secondTry.countDown(); throw BindException("Address already in use") }
    server.start()
    val thread = checkNotNull(server.acceptThread)
    try {
      assertTrue(secondTry.await(10, TimeUnit.SECONDS)) // now it waits 5 seconds
    } finally {
      server.stop()
    }
    thread.join(2_000)
    assertFalse("still waiting", thread.isAlive)
    server.start()
    assertSame(thread, server.acceptThread)
    assertEquals(2, tries.get())
  }

  @Test fun stoppingClosesTheSocketAndStartingTwiceRunsOneLoop() {
    val server = serverOn { Listener() }
    server.start()
    val thread = server.acceptThread
    server.start()
    assertNotNull(thread)
    assertSame(thread, server.acceptThread)
    val listener = nextOpened()
    try {
      assertTrue(answers(listener))
    } finally {
      server.stop()
    }
    thread!!.join(2_000)
    assertFalse(thread.isAlive)
    assertTrue(listener.isClosed)
    assertEquals("one socket, never opened again", 0, opened.size)
  }
}
