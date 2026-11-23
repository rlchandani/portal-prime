/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import com.immortal.launcher.memory.MemoryAccess

/**
 * The owner gate for *Teach Jarvis your voice*. The screen records the owner's own voice, so only the recognised adult
 * in front of a personal view may open it (plan §3.2: "appears only when the person in front is the owner. … a
 * household member can't open it"). Pure, so the gate is JVM-tested, mirroring [MemoryAccess] but independent of the
 * conversation-learning switch — recording a wake sample has nothing to do with learning from chats.
 *
 * Guests, children, teens, nobody recognised, and several people in view all lock the screen: a personal recording is
 * never opened when it could be someone else's voice or an unattended Portal.
 */
internal object WakeCaptureAccess {
  /** Who the camera sees right now, reduced to what this gate needs. */
  sealed interface Who {
    /** A shared view — nobody is recognised in front. */
    data object Nobody : Who

    /** Exactly one recognised person, with their [role]. */
    data class One(val role: MemoryAccess.Role) : Who

    /** Several people in view at once. */
    data object Several : Who
  }

  data class Inputs(val guestMode: Boolean, val kidsMode: Boolean, val who: Who)

  sealed interface Verdict {
    /** The recognised adult owner may record. */
    data object Owner : Verdict

    /** The screen is locked; [reason] drives the message shown. */
    data class Locked(val reason: Reason) : Verdict
  }

  enum class Reason { NOT_RECOGNISED, GUEST, CHILD, TEEN, SEVERAL }

  /** The owner is the single recognised adult in front, with no guest/kids mode and no one else in view. */
  fun decide(inputs: Inputs): Verdict {
    if (inputs.guestMode) return Verdict.Locked(Reason.GUEST)
    if (inputs.kidsMode) return Verdict.Locked(Reason.CHILD)
    return when (val who = inputs.who) {
      Who.Nobody -> Verdict.Locked(Reason.NOT_RECOGNISED)
      Who.Several -> Verdict.Locked(Reason.SEVERAL)
      is Who.One -> when (who.role) {
        MemoryAccess.Role.ADULT -> Verdict.Owner
        MemoryAccess.Role.TEEN -> Verdict.Locked(Reason.TEEN)
        MemoryAccess.Role.KID -> Verdict.Locked(Reason.CHILD)
      }
    }
  }
}
