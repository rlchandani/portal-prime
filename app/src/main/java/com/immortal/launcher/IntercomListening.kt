/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/** What a listening page must say about its connection. Silence alone never means the other room is quiet. */
internal enum class LanLink(val text: String) {
  LOST("Connection lost, reconnecting…"),
  BACK("Connection is back."),
}

/**
 * Listening that comes back by itself for as long as its page is open. The first connection either works or is
 * reported as failed; after that every loss is told at once and tried again. Blocking; no Android, no sockets.
 */
internal class IntercomListening<L : Any>(
    private val active: () -> Boolean,
    /** One attempt: connected and proven, or null. */
    private val connect: () -> L?,
    /** Plays until the stream is lost. */
    private val play: (L) -> Unit,
    private val pause: (Long) -> Unit,
    private val now: () -> Long,
    /** [LanLink.LOST] with true: also sound the alert. */
    private val tell: (LanLink, Boolean) -> Unit,
) {
  fun run(first: (Boolean) -> Unit) {
    var link: L? = connect()
    if (!active()) return
    first(link != null)
    var tries = 0
    while (link != null) {
      val since = now()
      play(link)
      if (!active()) return
      // A link that keeps breaking within seconds is one outage: one alert, and the waits go on growing.
      if (now() - since >= STEADY_MS) tries = 0
      tell(LanLink.LOST, tries == 0)
      link = null
      while (link == null) {
        pause(backoffMs(tries++))
        if (!active()) return
        link = connect()
        if (!active()) return
      }
      tell(LanLink.BACK, false)
    }
  }

  companion object {
    const val STEADY_MS = 10_000L
    private val BACKOFF_S = listOf(1L, 2L, 5L, 10L, 15L)

    fun backoffMs(tries: Int): Long = BACKOFF_S[tries.coerceIn(BACKOFF_S.indices)] * 1_000L
  }
}

/**
 * The sound of a lost intercom connection: what matters when nobody is looking at the screen. The person asked to
 * listen, so it sounds in quiet hours too, at a level that doesn't startle.
 */
internal object IntercomLinkAlert {
  private const val PINGS = 2
  private const val VOLUME = 0.4f

  fun lost(context: Context) = ChimePlayer.playPing(context.applicationContext, PINGS, VOLUME)
}
