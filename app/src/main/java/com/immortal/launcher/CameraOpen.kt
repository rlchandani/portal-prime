/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * One open of the camera, from asking for it to its end. Android answers an open later, on the user's camera thread, and
 * an open can't be taken back: a device that arrives after the end must still be closed, and the thread must live until
 * then. So [end] closes what there is, and only once no answer is outstanding the lease is given back and [finished] runs
 * (once; the thread may quit there).
 *
 * An open without an answer after [CameraOwner.ANSWER_MS] is over: [silent] tells the user, the lease goes back and
 * [finished] runs, on [later]'s thread since the user's own may be the one that hangs. A device that still arrives is
 * closed. Safe from any thread. Pure: [D] is the camera device.
 */
internal class CameraOpen<D : Any>(
    val lease: CameraLease,
    private val later: (delayMs: Long, task: () -> Unit) -> Unit,
    private val close: (D) -> Unit,
    private val silent: () -> Unit,
    private val finished: () -> Unit,
) {
  private val lock = Any()
  private var pending = false
  private var ended = false
  private var done = false
  private var device: D? = null

  /** Runs [open] if this hasn't ended and still has the camera; false when it didn't. A throw counts as an answer. */
  fun begin(open: () -> Unit): Boolean {
    synchronized(lock) {
      if (ended) return false
      pending = true
    }
    var began = false
    try {
      began = lease.open {
        later(CameraOwner.ANSWER_MS, ::giveUpWaiting)
        open()
      }
    } finally {
      if (!began) answered(null)
    }
    return began
  }

  /** The camera is open. False when it came too late and was closed again. */
  fun opened(camera: D): Boolean {
    val keep = synchronized(lock) {
      pending = false
      val wanted = !ended && lease.held
      if (wanted) device = camera
      wanted
    }
    try {
      if (!keep) close(camera)
    } finally {
      settle()
    }
    return keep
  }

  /** Android disconnected it or reported an error, before or after it was open. */
  fun gone(camera: D) = answered(camera)

  /** Closes the camera now, or as soon as it answers. More than once is fine. */
  fun end() {
    val held = synchronized(lock) {
      ended = true
      device.also { device = null }
    }
    try {
      held?.let(close)
    } finally {
      settle() // a close that throws must not keep the camera reserved
    }
  }

  private fun giveUpWaiting() {
    synchronized(lock) {
      if (!pending || done) return
      ended = true
      done = true
    }
    try {
      silent()
    } finally {
      lease.release()
      finished()
    }
  }

  private fun answered(camera: D?) {
    synchronized(lock) {
      pending = false
      if (device === camera) device = null
    }
    try {
      camera?.let(close)
    } finally {
      settle()
    }
  }

  private fun settle() {
    val last = synchronized(lock) {
      val over = ended && !pending && !done
      if (over) done = true
      over
    }
    if (!last) return
    lease.release()
    finished()
  }
}

/**
 * Someone who was refused the camera: [retry] runs when it is free, and [giveUp] when that took longer than
 * [CameraOwner.WAIT_MS] after the latest [ask]. [post] runs a task on the user's camera thread, where all of this lives.
 */
internal class CameraWait(
    private val leases: CameraLeases,
    private val post: (delayMs: Long, task: () -> Unit) -> Unit,
    private val retry: () -> Unit,
    private val giveUp: () -> Unit,
) {
  private var waiting = false
  private var latest = 0

  fun ask() {
    val mine = ++latest
    if (!waiting) {
      waiting = true
      leases.whenFree { post(0L) { waiting = false; retry() } }
    }
    post(CameraOwner.WAIT_MS) { if (waiting && mine == latest) giveUp() }
  }

  /** No longer asking: nothing gives up. [retry] may still run and must look for itself. */
  fun forget() { latest++ }
}

/**
 * When the photo wave has the camera: between [start] and [stop], except while someone more important uses it. [L] is one
 * look: everything that belongs to one open. No lock is held while a look opens or closes, so a call never waits for it.
 */
internal class WaveTurns<L : Any>(
    private val leases: CameraLeases,
    /** Runs the task a little later, once the last user has finished closing. */
    private val later: (() -> Unit) -> Unit,
    private val create: (CameraLease) -> L,
    private val open: (L) -> Unit,
    private val end: (L) -> Unit,
) {
  private var wanted = false
  private var look: L? = null

  fun start() {
    synchronized(this) { wanted = true }
    take()
  }

  fun stop() {
    val last = synchronized(this) {
      wanted = false
      look.also { look = null }
    }
    last?.let(end)
  }

  /** The system took the camera from [gone], or it couldn't open: the end until the next [start], if it is the current look. */
  fun over(gone: L) {
    synchronized(this) {
      if (look === gone) {
        look = null
        wanted = false
      }
    }
    end(gone)
  }

  private fun take() {
    if (!synchronized(this) { wanted && look == null }) return
    val lease = leases.acquire(CameraUser.WAVE, ::giveWay) ?: return waitForTurn()
    val next = try { create(lease) } catch (e: RuntimeException) {
      lease.release()
      throw e
    }
    val mine = synchronized(this) {
      val still = wanted && look == null
      if (still) look = next
      still
    }
    when {
      !mine -> end(next)
      !lease.held -> giveWay() // taken before there was a look to end
      else -> open(next)
    }
  }

  private fun giveWay() {
    val last = synchronized(this) { look.also { look = null } } ?: return
    end(last)
    waitForTurn()
  }

  private fun waitForTurn() = leases.whenFree { later(::take) }
}
