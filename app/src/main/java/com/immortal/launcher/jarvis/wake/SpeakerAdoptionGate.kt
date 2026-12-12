/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/**
 * When a clearly-passed wake ([SpeakerProfiles.adoptable]) may be adopted into its person's profile (Apple-style
 * implicit enrollment): only once Jarvis actually opened for it and stayed open [CONFIRM_MS] — the person engaged, so it
 * really was them saying "Hey Jarvis". Anything else drops it: another Portal won the arbitration, Jarvis failed to
 * open, the wake re-opened under Jarvis's card, or the card closed (a Hearthpane screen resumed) within [CONFIRM_MS],
 * which is how a false wake is cancelled. Immutable and pure (times are uptime ms), so every rule is JVM-tested; the
 * scored window rides along in memory only and is gone once adopted or dropped.
 */
internal data class SpeakerAdoptionGate(val pending: Candidate? = null, val openedAtMs: Long? = null) {
  /** A wake worth adopting: who it matched, the 1.5 s that was scored, and when it was heard. */
  class Candidate(val match: SpeakerMatch, val window: FloatArray, val heardAtMs: Long)

  /** Stage 3 reported an adoptable pass; it replaces any older candidate. */
  fun heard(candidate: Candidate): SpeakerAdoptionGate = SpeakerAdoptionGate(candidate, null)

  /** Jarvis opened at [nowMs] — for the pending wake only if that was heard within [OPEN_WINDOW_MS]; else it is stale. */
  fun opened(nowMs: Long): SpeakerAdoptionGate = when {
    pending == null || openedAtMs != null -> this
    nowMs - pending.heardAtMs in 0..OPEN_WINDOW_MS -> copy(openedAtMs = nowMs)
    else -> SpeakerAdoptionGate()
  }

  /** The wake did not become a Jarvis session (yielded, failed, under the card). */
  fun dropped(): SpeakerAdoptionGate = SpeakerAdoptionGate()

  /** A Hearthpane screen came back at [nowMs]: Jarvis's card closed. Within [CONFIRM_MS] that is a cancel. */
  fun hostResumed(nowMs: Long): SpeakerAdoptionGate =
      if (openedAtMs != null && nowMs - openedAtMs < CONFIRM_MS) SpeakerAdoptionGate() else this

  /** The candidate to adopt now, if Jarvis has stayed open long enough. */
  fun due(nowMs: Long): Candidate? = pending?.takeIf { openedAtMs != null && nowMs - openedAtMs >= CONFIRM_MS }

  /** After [due] was acted on. */
  fun adopted(): SpeakerAdoptionGate = SpeakerAdoptionGate()

  companion object {
    /** Jarvis must stay open this long after a wake for the wake to count as genuine. */
    const val CONFIRM_MS = 5_000L
    /** A wake opens Jarvis within the household arbitration window; a candidate older than this belongs to no session. */
    const val OPEN_WINDOW_MS = 3_000L
  }
}
