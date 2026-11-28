/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/**
 * The rule for the Jarvis orb's "engaged" breathing cue, kept pure so it is unit-tested (like [WakeIndicator]).
 *
 * The orb must NOT animate during the 24/7 passive-listening session — [HearthpaneWake.listening] stays true that
 * whole time, so binding the breathing ring to it pegged a ~60fps redraw on an always-on panel for a cue that, being
 * permanently on, told the user nothing. The ring should breathe only while a wake has actually been heard and Jarvis
 * is engaging it: from the wake until Jarvis opens, a clearer Portal wins the arbitration, or the detector pauses for
 * any reason other than the post-wake warm-mic handoff (which is still part of engaging this wake).
 */
internal object OrbEngagement {
  /** A wake word was just heard: start engaging (the orb begins to breathe). */
  fun afterWakeHeard(): Boolean = true

  /** This wake resolved — Jarvis opened its card, or a clearer Portal won: stop engaging, rest the ring. */
  fun afterResolved(): Boolean = false

  /**
   * The detector paused. [handingOff] is the post-wake warm-mic bridge, which is still part of engaging the wake, so
   * engagement is kept ([current]); any other pause (call, dream, mic lost/muted) is not a wake, so it rests.
   */
  fun afterPause(handingOff: Boolean, current: Boolean): Boolean = handingOff && current
}
