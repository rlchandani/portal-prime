/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.IntercomAskWire.Answer.Kind

/**
 * The asking Portal's view of one "ask to listen" request (owner-approved 2026-12-04): a minute
 * for the other room to answer, then it cancels itself; every outcome is shown on the row. Pure
 * and unit-tested (IntercomAskBookTest); [IntercomAsk] drives it from the bus and the clock.
 */
internal object IntercomAskBook {
  const val ANSWER_WINDOW_MS = 60_000L
  /** The room that allowed it keeps the limit too, in case the other Portal doesn't; a little longer, so that one can say why. */
  const val ON_AIR_LIMIT_MS = IntercomListening.LIMIT_MS + 30_000L

  /** A session under way since [sinceMs] must end now. Both on a clock that nobody can set. */
  fun overTime(sinceMs: Long, nowMs: Long, limitMs: Long): Boolean = nowMs - sinceMs >= limitMs

  data class Peer(val id: String, val name: String, val host: String)

  sealed interface Status {
    data object Idle : Status
    data class Asking(val peer: Peer, val sid: String, val deadlineMs: Long, val seen: Boolean = false) : Status
    /** Allowed: the room is starting its broadcast and this Portal is connecting to it. */
    data class Connecting(val peer: Peer, val sid: String) : Status
    data class Listening(val peer: Peer, val sid: String, val sinceMs: Long) : Status
    data class Declined(val peer: Peer) : Status
    data class NoAnswer(val peer: Peer) : Status
    data class Busy(val peer: Peer) : Status
    data class NoMic(val peer: Peer) : Status
    /** The session or connection ended; [why] is the line shown on the row. */
    data class Ended(val peer: Peer, val why: String) : Status
  }

  fun start(peer: Peer, sid: String, nowMs: Long): Status = Status.Asking(peer, sid, nowMs + ANSWER_WINDOW_MS)

  fun secondsLeft(status: Status, nowMs: Long): Int =
      if (status is Status.Asking) (((status.deadlineMs - nowMs).coerceAtLeast(0) + 999) / 1000).toInt() else 0

  fun tick(status: Status, nowMs: Long): Status =
      if (status is Status.Asking && nowMs >= status.deadlineMs) Status.NoAnswer(status.peer) else status

  fun onAnswer(status: Status, sid: String, kind: Kind, nowMs: Long): Status {
    if (status !is Status.Asking || status.sid != sid) return status
    if (nowMs >= status.deadlineMs) return Status.NoAnswer(status.peer)
    return when (kind) {
      Kind.SEEN -> status.copy(seen = true)
      Kind.ALLOW -> Status.Connecting(status.peer, sid)
      Kind.DECLINE -> Status.Declined(status.peer)
      Kind.BUSY -> Status.Busy(status.peer)
      Kind.NO_MIC -> Status.NoMic(status.peer)
    }
  }

  /** The page was taken off the screen: a question is taken back, but sound that stops leaves its reason on the row. */
  fun left(status: Status): Status = when (status) {
    is Status.Connecting -> Status.Ended(status.peer, IntercomNight.LISTENING_STOPPED)
    is Status.Listening -> Status.Ended(status.peer, IntercomNight.LISTENING_STOPPED)
    else -> Status.Idle
  }


  /** The names on the banner. Before anybody is connected it is the one that asked. */
  fun listening(ids: Set<String>, asker: String, askerName: String, name: (String) -> String?): List<String> =
      ids.sortedBy { it != asker }.map { if (it == asker) askerName else name(it) ?: "Another Portal" }.ifEmpty { listOf(askerName) }

  /** "Den", "Den and Hall", "Den, Hall and Office". */
  fun andList(names: List<String>): String =
      if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()

  /** A room said Allow to a question that is no longer open here. */
  fun allowedTooLate(status: Status, sid: String, kind: Kind): Boolean = kind == Kind.ALLOW && sid(status) != sid

  fun sid(status: Status): String? = when (status) {
    is Status.Asking -> status.sid
    is Status.Connecting -> status.sid
    is Status.Listening -> status.sid
    else -> null
  }

  fun peer(status: Status): Peer? = when (status) {
    Status.Idle -> null
    is Status.Asking -> status.peer
    is Status.Connecting -> status.peer
    is Status.Listening -> status.peer
    is Status.Declined -> status.peer
    is Status.NoAnswer -> status.peer
    is Status.Busy -> status.peer
    is Status.NoMic -> status.peer
    is Status.Ended -> status.peer
  }

  fun title(status: Status): String = when (status) {
    is Status.Asking -> "Asking ${status.peer.name}…"
    is Status.Connecting -> "Connecting to ${status.peer.name}…"
    else -> peer(status)?.name.orEmpty()
  }

  fun detail(status: Status, nowMs: Long): String = when (status) {
    Status.Idle -> ""
    is Status.Asking -> if (status.seen) "${status.peer.name} has your request" else "Waiting for someone to allow"
    is Status.Connecting -> "Allowed · starting the room's microphone"
    is Status.Listening -> "Listening · " + clock((nowMs - status.sinceMs).coerceAtLeast(0) / 1000)
    is Status.Declined -> "${status.peer.name} declined"
    is Status.NoAnswer -> "No answer · request cancelled after 1 minute"
    is Status.Busy -> "${status.peer.name} can't be listened to right now"
    is Status.NoMic -> "${status.peer.name} can't use its microphone right now"
    is Status.Ended -> status.why
  }

  /** m:ss, the elapsed time on the listening row and the asked room's banner. */
  fun clock(seconds: Long): String = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
