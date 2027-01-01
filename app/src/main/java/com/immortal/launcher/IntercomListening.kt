/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock

/** What a listening page must say about its connection. Silence alone never means the other room is quiet. */
internal enum class LanLink(val text: String) {
  LOST("Connection lost, reconnecting…"),
  BACK("Connection is back."),
}

/**
 * Listening that comes back by itself while its page is open. The first connection either works or is reported as
 * failed; after that every loss is told at once and tried again, for up to [GIVE_UP_MS]. It ends for good, with a
 * reason, when the other room ends its broadcast, when that time is up, or when the other room is by now running a
 * different broadcast: only a person's tap joins a new one. Blocking; no Android, no sockets.
 */
internal class IntercomListening<L : Any>(
    private val active: () -> Boolean,
    /** One attempt: connected and proven, or null. */
    private val connect: () -> L?,
    /** Plays until the stream stops: true when the other room ended it, false when it was lost. */
    private val play: (L) -> Boolean,
    /** Both are connections to the same broadcast. */
    private val same: (L, L) -> Boolean,
    /** Leaves a connection that won't be played. */
    private val leave: (L) -> Unit,
    private val pause: (Long) -> Unit,
    private val now: () -> Long,
    private val tell: (LanLink) -> Unit,
    /** The room closes by itself when it doesn't hear from us: trying for an hour would be for nothing. */
    private val roomCloses: () -> Boolean = { false },
    private val limitMs: Long = LIMIT_MS,
) {
  /** Null when [active] turned false or the first connection failed. */
  fun run(first: (Boolean) -> Unit): LanAudioEnd? {
    val chosen = connect()
    if (!active()) return null
    first(chosen != null)
    var link: L = chosen ?: return null
    var tries = 0
    var lostAt = 0L
    val began = now()
    while (true) {
      val since = now()
      val ended = play(link)
      if (!active()) return null
      if (ended) return LanAudioEnd.ROOM_ENDED
      if (now() - began >= limitMs) return LanAudioEnd.LIMIT_REACHED
      // A link that keeps breaking within seconds is one outage: the waits go on growing, and so does its hour. A room
      // that waits for signs of life has just had one.
      if (roomCloses() || tries == 0 || now() - since >= STEADY_MS) { tries = 0; lostAt = now() }
      tell(LanLink.LOST)
      var next: L? = null
      var took = FIRST_RETRY_TOOK_MS
      while (next == null) {
        if (now() - began >= limitMs) return LanAudioEnd.LIMIT_REACHED
        if (roomCloses() && now() - lostAt >= ROOM_CLOSES_MS) return LanAudioEnd.ROOM_CLOSED
        if (now() - lostAt >= GIVE_UP_MS) return LanAudioEnd.GAVE_UP
        // The room doesn't wait long, so it is tried all the time.
        pause(if (roomCloses()) (RETRY_MS - took).coerceIn(MIN_PAUSE_MS, RETRY_MS) else backoffMs(tries++))
        if (!active()) return null
        val asked = now()
        next = connect()
        took = now() - asked
        if (!active()) return null
      }
      if (!same(chosen, next)) {
        leave(next)
        return LanAudioEnd.NEW_BROADCAST
      }
      link = next
      tell(LanLink.BACK)
    }
  }

  companion object {
    /** Nobody is listened to for a whole night because of one tap. [play] must return when it is over. */
    const val LIMIT_MS = 2 * 60 * 60_000L
    /** Counted from when the loss is noticed: by then the room has closed. */
    const val ROOM_CLOSES_MS = IntercomWait.SILENT_MS
    /** From one try to the next at a room that closes soon; the first comes after a second. */
    const val RETRY_MS = 2_500L
    private const val FIRST_RETRY_TOOK_MS = 1_500L
    private const val MIN_PAUSE_MS = 500L
    const val STEADY_MS = 10_000L
    /** How long a lost connection is tried again; a broadcast waits as long for it ([IntercomWait]). */
    const val GIVE_UP_MS = 60 * 60_000L
    private val BACKOFF_S = listOf(1L, 2L, 5L, 10L, 15L)

    fun backoffMs(tries: Int): Long = BACKOFF_S[tries.coerceIn(BACKOFF_S.indices)] * 1_000L
  }
}

/** Lets the alert sound at most once per [gapMs], whatever the connection does in between. The screen always tells. */
internal class IntercomAlertGate(private val gapMs: Long = GAP_MS) {
  private var last: Long? = null

  @Synchronized fun sounds(nowMs: Long): Boolean =
      (last?.let { nowMs - it >= gapMs } ?: true).also { if (it) last = nowMs }

  companion object {
    const val GAP_MS = 10 * 60_000L
  }
}

/**
 * When a loss is heard while listening to a room that allowed it: once per outage, [AFTER_MS] after it was noticed and so
 * about ten seconds after the sound stopped, if it isn't back by then. Every outage, however soon after the last. A link
 * that breaks again within [IntercomListening.STEADY_MS] is still the same outage. Main thread.
 */
internal class IntercomLoss(private val later: (Long, () -> Unit) -> Unit, private val now: () -> Long, private val sound: () -> Unit) {
  private var since = 0L
  private var backAt: Long? = 0L
  private var heard = false
  private var outage = 0
  private var fresh = true

  fun told(link: LanLink) {
    if (link == LanLink.BACK) { backAt = now(); return }
    val back = backAt ?: return // already lost
    if (fresh || now() - back >= IntercomListening.STEADY_MS) { fresh = false; outage++; since = now(); heard = false }
    backAt = null
    val which = outage
    later((since + AFTER_MS - now()).coerceAtLeast(0L)) {
      if (which == outage && backAt == null && !heard) { heard = true; sound() }
    }
  }

  /** The session is over, in whatever way, or a new one begins. */
  fun over() { outage++; fresh = true; backAt = 0L }

  companion object {
    const val AFTER_MS = 5_000L
  }
}

/**
 * The sound of a lost intercom connection: what matters when nobody is looking at the screen. The person asked to
 * listen, so it sounds in quiet hours too, at a level that doesn't startle, and not again for ten minutes.
 */
internal object IntercomLinkAlert {
  private const val PINGS = 2
  private const val VOLUME = 0.4f
  private val gate = IntercomAlertGate()

  fun told(context: Context, link: LanLink) {
    if (link == LanLink.LOST && gate.sounds(SystemClock.elapsedRealtime()))
      ChimePlayer.playPing(context.applicationContext, PINGS, VOLUME)
  }

  /** One ping, for a loss; the end has two. */
  fun lost(context: Context) = ChimePlayer.playPing(context.applicationContext, 1, VOLUME)

  /** Listening is over and nobody here ended it. It happens once, so no gate: a loss just before must not hide it. */
  fun ended(context: Context) = ChimePlayer.playPing(context.applicationContext, PINGS, VOLUME)
}
