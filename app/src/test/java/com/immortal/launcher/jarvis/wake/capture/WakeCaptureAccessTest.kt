/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import com.immortal.launcher.jarvis.wake.capture.WakeCaptureAccess.Reason
import com.immortal.launcher.jarvis.wake.capture.WakeCaptureAccess.Verdict
import com.immortal.launcher.jarvis.wake.capture.WakeCaptureAccess.Who
import com.immortal.launcher.memory.MemoryAccess
import org.junit.Assert.assertEquals
import org.junit.Test

/** Only the single recognised adult in front may open *Teach Jarvis your voice*. */
class WakeCaptureAccessTest {
  private fun decide(who: Who, guest: Boolean = false, kids: Boolean = false) =
      WakeCaptureAccess.decide(WakeCaptureAccess.Inputs(guestMode = guest, kidsMode = kids, who = who))

  @Test fun theRecognisedAdultIsTheOwner() {
    assertEquals(Verdict.Owner, decide(Who.One(MemoryAccess.Role.ADULT)))
  }

  @Test fun guestModeLocksEvenForAnAdult() {
    assertEquals(Verdict.Locked(Reason.GUEST), decide(Who.One(MemoryAccess.Role.ADULT), guest = true))
  }

  @Test fun kidsModeLocksEvenForAnAdult() {
    assertEquals(Verdict.Locked(Reason.CHILD), decide(Who.One(MemoryAccess.Role.ADULT), kids = true))
  }

  @Test fun aTeenOrKidIsLocked() {
    assertEquals(Verdict.Locked(Reason.TEEN), decide(Who.One(MemoryAccess.Role.TEEN)))
    assertEquals(Verdict.Locked(Reason.CHILD), decide(Who.One(MemoryAccess.Role.KID)))
  }

  @Test fun nobodyOrSeveralIsLocked() {
    assertEquals(Verdict.Locked(Reason.NOT_RECOGNISED), decide(Who.Nobody))
    assertEquals(Verdict.Locked(Reason.SEVERAL), decide(Who.Several))
  }
}
