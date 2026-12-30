/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The presence entity's state in Home Assistant: only ever ON or OFF, because an automation may wait for the change from
 * on to off, or take anything that isn't "on" for an empty room. Not being sure never turns ON into OFF while the screen
 * is lit: somebody may be sitting there. How sure it is stands in the entity's attributes.
 *
 * It remembers its last answer, so it must hear every change of [PresenceState] in order, also without a connection.
 * One thread only.
 */
internal class MqttPresence(private val cameraSees: () -> Boolean = { PresenceHub.cameraSeesSomebody }) {
  /** Null after a start: whatever was said before it, nobody knows what happened meanwhile. */
  private var somebody: Boolean? = null

  fun payload(st: PresenceState, screenOn: () -> Boolean): String {
    val now = when {
      st.presence == Presence.PRESENT -> true
      st.presence == Presence.ABSENT && st.confident -> false
      // Unsure from here on. A dark screen says nothing against somebody the camera still sees.
      cameraSees() -> true
      !screenOn() -> false
      // The camera's "nobody" is in doubt: neither it nor the doubt is reason enough for another answer.
      st.presence == Presence.ABSENT -> somebody ?: true
      else -> true // nothing is known: the panel is in use
    }
    somebody = now
    return if (now) "ON" else "OFF"
  }
}
