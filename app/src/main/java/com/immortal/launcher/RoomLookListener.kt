/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import java.io.Closeable
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/**
 * Listens for the paired button while somebody has allowed pictures: made when they are allowed, closed when that ends,
 * never used again. Before and after there is no socket, thread or timer.
 *
 * Each connection signs in, subscribes ([DoorbellSocketProtocol]) and then reads the button once, so everything from
 * before counts as old ([RoomLookPresses]). [onPress] is told of a new press by the paired person and decides the rest.
 *
 * It gives up ([onGiveUp], which must end the permission) when the token is refused, after [MAX_FAILURES] connections in
 * a row that didn't work, and when [stillAllowed] says no, asked every [Times.checkMs]. Logs hold codes only.
 *
 * Everything runs on one thread of its own; [close] may be called from any and doesn't wait.
 */
internal class RoomLookListener(
    private val line: () -> RoomLookLine?,
    private val stillAllowed: () -> Boolean,
    private val onPress: () -> Unit,
    private val onReady: () -> Unit,
    private val onGiveUp: () -> Unit,
    private val ha: RoomLookHa = RoomLookHa(),
    private val times: Times = Times(),
    private val log: (String) -> Unit = { Log.i(TAG, it) },
) : Closeable {
  /**
   * [setupMs]: a connection that isn't ready by then has hung. [steadyMs]: one that lasted this long worked, so the next
   * failure is the first again.
   */
  class Times(val setupMs: Long = 20_000L, val checkMs: Long = 10_000L, val steadyMs: Long = 60_000L,
              val retryMs: (failed: Int) -> Long = DoorbellBackoff::delayMs)

  private val worker = ScheduledThreadPoolExecutor(1, ThreadFactory { task -> Thread(task, THREAD).apply { isDaemon = true } }).apply {
    setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
    setRemoveOnCancelPolicy(true)
  }
  @Volatile private var closed = false
  @Volatile private var link: Link? = null
  private var presses: RoomLookPresses? = null
  private var failures = 0

  fun start(): RoomLookListener {
    later {
      check()
      connect()
    }
    return this
  }

  override fun close() {
    closed = true
    worker.shutdown() // not shutdownNow: this may be the worker itself, on its way to storing something
    link?.cancel()
  }

  /** [task] on the worker, unless it is closed by then. One that fails ends everything: better off than half on. */
  private fun later(delayMs: Long = 0L, task: () -> Unit) {
    val guarded = Runnable {
      if (!closed) runCatching(task).onFailure { giveUp("failed ${it.javaClass.simpleName}") }
    }
    try {
      worker.schedule(guarded, delayMs, TimeUnit.MILLISECONDS)
    } catch (_: RejectedExecutionException) {
      // Closed meanwhile: nothing is left to do.
    }
  }

  private fun giveUp(code: String) {
    if (closed) return
    log("room picture listener off: $code")
    close()
    onGiveUp()
  }

  private fun check() {
    if (!stillAllowed()) return giveUp(RoomLookRefusal.NOT_ALLOWED.code)
    later(times.checkMs) { check() }
  }

  private fun connect() {
    if (closed) return
    val to = line() ?: return giveUp(RoomLookRefusal.HA_CHANGED.code)
    val next = Link(to, presses ?: RoomLookPresses(to.userId).also { presses = it })
    link = next
    next.open()
    if (closed) next.cancel()
  }

  /** One connection. Its callbacks come from OkHttp's threads and hop to the worker; those of an older one are ignored. */
  private inner class Link(private val to: RoomLookLine, private val presses: RoomLookPresses) : WebSocketListener() {
    private val talk = DoorbellSocketProtocol(to.token, listOf(to.button))
    @Volatile private var socket: WebSocket? = null
    @Volatile private var reading: Call? = null
    private var readyNs: Long? = null

    fun open() {
      socket = ha.socket(to.target, this) ?: return giveUp(RoomLookProblem.BAD_ADDRESS.code)
      mine(times.setupMs) { if (readyNs == null) dropped("hung") }
    }

    fun cancel() {
      socket?.cancel()
      reading?.cancel()
    }

    private fun mine(delayMs: Long = 0L, task: () -> Unit) = later(delayMs) { if (link === this) task() }

    override fun onMessage(webSocket: WebSocket, text: String) = mine { talk.onMessage(text).forEach { if (link === this) handle(it) } }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = mine { dropped("closed") }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = mine { dropped(RoomLookHa.problem(t).code) }

    private fun handle(out: DoorbellSocketProtocol.Out) {
      when (out) {
        is DoorbellSocketProtocol.Out.Send -> socket?.send(out.text)
        is DoorbellSocketProtocol.Out.Change -> if (readyNs != null && presses.accepts(out.old, out.new)) onPress()
        DoorbellSocketProtocol.Out.Ready -> ready()
        DoorbellSocketProtocol.Out.AuthFailed -> giveUp(RoomLookProblem.TOKEN_REFUSED.code)
        DoorbellSocketProtocol.Out.Failed -> dropped("not_subscribed")
      }
    }

    /** Subscribed: read the button. Presses that arrive meanwhile wait for the worker, and count as old. */
    private fun ready() {
      val answer = ha.get(to.target, to.token, "api/states/${to.button}") { call ->
        reading = call
        if (closed) call.cancel()
      }
      reading = null
      if (closed) return
      when (answer) {
        is RoomLookAnswer.Failed ->
          if (answer.why == RoomLookProblem.TOKEN_REFUSED) giveUp(answer.why.code) else dropped(answer.why.code)
        is RoomLookAnswer.Text -> {
          val state = runCatching { JSONObject(answer.text).getString("state") }.getOrNull() ?: return dropped(RoomLookProblem.BAD_ANSWER.code)
          presses.seen(state)
          readyNs = System.nanoTime()
          log("room picture listener ready")
          onReady()
        }
      }
    }

    private fun dropped(code: String) {
      link = null
      cancel()
      val lasted = readyNs?.let { TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - it) } ?: 0L
      if (lasted >= times.steadyMs) failures = 0
      failures++
      log("room picture listener dropped: $code")
      if (failures >= MAX_FAILURES) giveUp("too_many_failures") else later(times.retryMs(failures - 1)) { connect() }
    }
  }

  companion object {
    private const val TAG = "HearthpaneRoomLook"
    const val THREAD = "hearthpane-room-look-listen"
    /** With [DoorbellBackoff] about 25 minutes: longer than a restart of Home Assistant takes. */
    const val MAX_FAILURES = 30
  }
}

/** Holds the one [RoomLookListener] there is while pictures are allowed. [stop] never waits. */
internal class RoomLookWatch(private val listen: () -> Closeable) {
  private val current = AtomicReference<Closeable?>(null)
  val on: Boolean get() = current.get() != null

  fun start() { current.getAndSet(listen())?.close() }

  fun stop() { current.getAndSet(null)?.close() }
}
