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
      // A link that keeps breaking within seconds is one outage: the waits go on growing, and so does its hour.
      if (tries == 0 || now() - since >= STEADY_MS) { tries = 0; lostAt = now() }
      tell(LanLink.LOST)
      var next: L? = null
      while (next == null) {
        if (now() - began >= limitMs) return LanAudioEnd.LIMIT_REACHED
        if (roomCloses() && now() - lostAt >= ROOM_CLOSES_MS) return LanAudioEnd.ROOM_CLOSED
        if (now() - lostAt >= GIVE_UP_MS) return LanAudioEnd.GAVE_UP
        pause(backoffMs(tries++))
        if (!active()) return null
        next = connect()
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
    /** By then the room has closed, however late the loss was noticed. */
    const val ROOM_CLOSES_MS = IntercomWait.SILENT_MS + 10_000L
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

  /** Listening is over and nobody here ended it. It happens once, so no gate: a loss just before must not hide it. */
  fun ended(context: Context) = ChimePlayer.playPing(context.applicationContext, PINGS, VOLUME)
}
