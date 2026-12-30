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
      st.confident && cameraSaysNobody(st) -> false
      // A screen that goes dark (by hand, by a timer, from Home Assistant) says nothing against somebody the camera sees.
      cameraSees() -> true
      st.presence == Presence.ABSENT && st.confident -> false
      // Unsure from here on.
      !screenOn() -> false
      // "Nobody" is in doubt: neither it nor the doubt is reason enough for another answer. After a dark screen that means
      // OFF until a touch: light alone is no sign of anybody.
      st.presence == Presence.ABSENT -> somebody ?: true
      else -> true // nothing is known: the panel is in use
    }
    somebody = now
    return if (now) "ON" else "OFF"
  }
}
