/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log

/** Who may use this Portal's one usable camera (camera 0), most important first. The order is the rule. */
internal enum class CameraUser {
  CALL,
  VIDEO_MESSAGE,
  FACE_SETUP,
  FACE_GLANCE,
  /** One picture for Home Assistant. It never interrupts anything above it. */
  ROOM_PICTURE,
  WAVE,
}

/** The right to have the camera open. [release] it once the camera is closed; more than once is fine. */
internal class CameraLease internal constructor(
    val user: CameraUser,
    private val leases: CameraLeases,
    internal val onLost: () -> Unit,
) {
  /** False after [release], and from the moment someone else took the camera. */
  val held: Boolean get() = leases.holds(this)

  fun release() = leases.release(this)

  /**
   * Runs [block], which opens the camera, unless the lease is lost; false then. Opens run one at a time, so an open
   * that began before the camera was taken is over before the new user's, and can't cut that one off afterwards.
   */
  fun open(block: () -> Unit): Boolean = leases.open(this, block)
}

/**
 * One lease for one camera. A second open of the same camera in one app makes Android disconnect the first, so
 * whoever opens camera 0 asks here first:
 * - a more important user holds it: refused, and the open doesn't happen;
 * - a less important one holds it: that one is told ([CameraLease.onLost]) and closes; the newcomer has the lease;
 * - the same kind holds it: the newest wins, as Android does it (a new call may start while the last one still closes).
 *
 * Callbacks run on the caller's thread, outside the lock. They hand the closing to the loser's own thread, and may arrive before [acquire] has
 * returned to the user they are for. Pure, so every pair of users is tested on the JVM.
 */
internal class CameraLeases(private val warn: (String) -> Unit) {
  private val lock = Any()
  /** Held during an open only, never together with [lock] except to look at [holder]. */
  private val opens = Any()
  private var holder: CameraLease? = null
  private var waiting: List<() -> Unit> = emptyList()

  fun acquire(user: CameraUser, onLost: () -> Unit): CameraLease? {
    val lease = CameraLease(user, this, onLost)
    val loser = synchronized(lock) {
      val current = holder
      if (current != null && current.user < user) return null
      holder = lease
      current
    }
    loser?.let { run("camera user ${it.user} on losing the camera", it.onLost) }
    return lease
  }

  /** Runs [block] once, as soon as nobody holds the camera (now, if nobody does). It still has to [acquire]. */
  fun whenFree(block: () -> Unit) {
    val now = synchronized(lock) {
      if (holder != null) waiting = waiting + block
      holder == null
    }
    if (now) run("camera waiter", block)
  }

  internal fun holds(lease: CameraLease): Boolean = synchronized(lock) { holder === lease }

  internal fun open(lease: CameraLease, block: () -> Unit): Boolean = synchronized(opens) {
    if (holds(lease)) { block(); true } else false
  }

  internal fun release(lease: CameraLease) {
    val next = synchronized(lock) {
      if (holder !== lease) return
      holder = null
      waiting.also { waiting = emptyList() }
    }
    next.forEach { run("camera waiter", it) }
  }

  /** One user's failure must not stop another one from getting the camera. */
  private fun run(what: String, block: () -> Unit) {
    runCatching(block).onFailure { warn("$what failed: ${it.javaClass.simpleName}") }
  }
}

/** Camera 0 of this Portal. Everything in Hearthpane that opens it goes through here. */
internal object CameraOwner {
  private const val TAG = "HearthpaneCamera"
  /**
   * How long someone who was refused waits before giving up. A call that just ended needs a moment to close the camera,
   * and a glance or a video message often starts exactly then.
   */
  const val WAIT_MS = 2_000L
  val leases = CameraLeases { Log.w(TAG, it) }

  fun acquire(user: CameraUser, onLost: () -> Unit): CameraLease? = leases.acquire(user, onLost)
}
