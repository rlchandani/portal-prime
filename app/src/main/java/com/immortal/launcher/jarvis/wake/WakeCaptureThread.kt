/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher.jarvis.wake

/**
 * The capture thread of one wake engine, never two at once. Loading the models can outlast [stop]'s short wait, so a
 * session started meanwhile first lets the old one end, and [close] frees the models only after that: both would
 * otherwise use the same native model state. Call everything here from one thread (the main one), except [active].
 */
internal class WakeCaptureThread(private val name: String, private val joinMs: Long, private val body: (Session) -> Unit) {
  /** One start-to-stop; a stopped session never comes back to life when a newer one starts. */
  class Session {
    @Volatile var live = true
      private set

    fun end() { live = false }
  }

  @Volatile private var session: Session? = null
  private var thread: Thread? = null

  val active: Boolean get() = session?.live == true

  fun start() {
    if (active) return
    var before = thread?.takeIf { it.isAlive }
    val mine = Session()
    session = mine
    thread = Thread({
      before?.join()
      before = null // Android keeps a finished thread's Runnable: this would chain every past session in memory
      if (mine.live) body(mine)
    }, name).apply { isDaemon = true; start() }
  }

  /** Ends the session at once and waits up to [joinMs] for its thread. */
  fun stop() {
    val mine = session ?: return
    if (!mine.live) return
    mine.end()
    thread?.let { runCatching { it.join(joinMs) } }
  }

  /** Stops, then runs [free] when no thread is left: here if it has ended, else on a thread that waits for it. */
  fun close(free: () -> Unit) {
    stop()
    val last = thread
    if (last == null || !last.isAlive) return free()
    Thread({ last.join(); free() }, "$name-close").apply { isDaemon = true; start() }
  }
}
