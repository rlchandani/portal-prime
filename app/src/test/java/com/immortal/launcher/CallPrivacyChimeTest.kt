package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** "Never silent · always a chime": the drop-in / auto-answer chime can't be turned down to nothing. */
class CallPrivacyChimeTest {
  @Test fun aZeroOrLowRingVolumeStillChimesAudibly() {
    assertEquals(CallRinger.PRIVACY_MIN_PCT, CallRinger.privacyVolume(0))
    assertEquals(CallRinger.PRIVACY_MIN_PCT, CallRinger.privacyVolume(10))
    assertEquals(85, CallRinger.privacyVolume(85))
  }

  @Test fun aSoundPlayedOnceKeepsItsTrackUntilItHasFullyLeftTheSpeaker() {
    assertEquals(1500L, CallRinger.onceMs(CallingRingtones.SAMPLE_RATE))
    assertEquals(500L, CallRinger.onceMs(0))
  }
}
