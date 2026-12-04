/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import com.immortal.launcher.jarvis.wake.WakePolicy.Decision
import com.immortal.launcher.jarvis.wake.WakePolicy.Reason
import org.junit.Assert.assertEquals
import org.junit.Test

/** When Hearthpane may listen for "Hey Jarvis": every pause rule, and which reason wins. */
class WakePolicyTest {
  private val listening = WakePolicy.Facts(
      enabled = true, micPermission = true, jarvisInstalled = true, modelReady = true, screenInteractive = true,
      dreaming = false, hostResumed = true, callActive = false, systemCall = false, micMuted = false,
      cameraInUse = false, micClaimed = false, handingOff = false)

  private fun pausedFor(facts: WakePolicy.Facts) = (WakePolicy.decide(facts) as Decision.Pause).reason

  @Test fun aHearthpaneScreenInFrontWithNothingElseOnTheMicListens() {
    assertEquals(Decision.Listen, WakePolicy.decide(listening))
  }

  @Test fun everyRequiredConditionPausesWhenMissing() {
    assertEquals(Reason.DISABLED, pausedFor(listening.copy(enabled = false)))
    assertEquals(Reason.NO_PERMISSION, pausedFor(listening.copy(micPermission = false)))
    assertEquals(Reason.NO_JARVIS, pausedFor(listening.copy(jarvisInstalled = false)))
    assertEquals(Reason.NO_MODEL, pausedFor(listening.copy(modelReady = false)))
  }

  @Test fun aMuteOnThisPortalPausesTheWakeWordButTheSwitchStillWins() {
    assertEquals(Reason.MUTED, pausedFor(listening.copy(muted = true)))
    assertEquals(Reason.DISABLED, pausedFor(listening.copy(muted = true, enabled = false)))
  }

  @Test fun screenOffAndTheDreamPause() {
    assertEquals(Reason.SCREEN_OFF, pausedFor(listening.copy(screenInteractive = false)))
    assertEquals(Reason.DREAMING, pausedFor(listening.copy(dreaming = true)))
  }

  /** The idle photo frame is a Hearthpane Activity in front: it listens like Home; only the system dream can't. */
  @Test fun thePhotoFrameActivityListensButTheSystemDreamDoesNot() {
    assertEquals(Decision.Listen, WakePolicy.decide(listening))
    assertEquals(Reason.DREAMING, pausedFor(listening.copy(dreaming = true, hostResumed = true)))
  }

  @Test fun theFrameStillHonoursTheOffSwitch() {
    assertEquals(Reason.DISABLED, pausedFor(listening.copy(enabled = false)))
  }

  /** Wake listens around the clock: quiet hours silence Jarvis's voice, not its ears. */
  @Test fun quietHoursDoNotPauseWake() {
    assertEquals(Decision.Listen, WakePolicy.decide(listening))
  }

  @Test fun aMutedMicOrPrivacySwitchPauses() {
    assertEquals(Reason.MIC_MUTED, pausedFor(listening.copy(micMuted = true)))
  }

  @Test fun anotherAppsCallPausesAndOutranksAMuteAsInJarvis() {
    assertEquals(Reason.CALL, pausedFor(listening.copy(systemCall = true)))
    assertEquals(Reason.CALL, pausedFor(listening.copy(systemCall = true, micMuted = true)))
    assertEquals(Reason.CALL, pausedFor(listening.copy(callActive = true, micMuted = true)))
  }

  @Test fun aMuteOutranksTheCamera() {
    assertEquals(Reason.MIC_MUTED, pausedFor(listening.copy(micMuted = true, cameraInUse = true)))
  }

  @Test fun anotherAppOrJarvissCardInFrontPauses() {
    assertEquals(Reason.NOT_IN_FRONT, pausedFor(listening.copy(hostResumed = false)))
    assertEquals(Reason.HANDING_OFF, pausedFor(listening.copy(handingOff = true)))
  }

  @Test fun callsTheCameraAndOtherRecordingsPause() {
    assertEquals(Reason.CALL, pausedFor(listening.copy(callActive = true)))
    assertEquals(Reason.CAMERA, pausedFor(listening.copy(cameraInUse = true)))
    assertEquals(Reason.MIC_BUSY, pausedFor(listening.copy(micClaimed = true)))
  }

  @Test fun theOffSwitchIsTheReasonShownEvenWhenOtherThingsAlsoPause() {
    assertEquals(Reason.DISABLED, pausedFor(listening.copy(enabled = false, callActive = true)))
    assertEquals(Reason.SCREEN_OFF, pausedFor(listening.copy(screenInteractive = false, hostResumed = false)))
    assertEquals(Reason.CALL, pausedFor(listening.copy(callActive = true, cameraInUse = true, micClaimed = true)))
  }
}
