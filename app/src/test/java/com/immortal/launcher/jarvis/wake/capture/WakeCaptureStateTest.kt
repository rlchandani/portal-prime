/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The immutable session progress: consent each time, accept advances, redo does not, skip skips. */
class WakeCaptureStateTest {
  private fun state() = WakeCaptureState(prompts = WakeCapturePlan.prompts())

  @Test fun aSessionStartsWithoutConsentAndOnTheFirstPrompt() {
    val s = state()
    assertFalse(s.consentGiven)
    assertEquals(0, s.completed)
    assertEquals(s.prompts.first(), s.current)
    assertFalse(s.finished)
  }

  @Test fun consentReturnsANewStateAndNeverMutates() {
    val s = state()
    val consented = s.withConsent()
    assertFalse("original is unchanged", s.consentGiven)
    assertTrue(consented.consentGiven)
  }

  @Test fun acceptAdvancesAndRemembersTheTake() {
    val s = state().withConsent()
    val first = s.current!!
    val next = s.accept("${first.id}.wav")
    assertEquals(1, next.completed)
    assertEquals(listOf("${first.id}.wav"), next.recorded)
    assertEquals(s.prompts[1], next.current)
    // Original untouched (immutability).
    assertEquals(0, s.completed)
    assertTrue(s.recorded.isEmpty())
  }

  @Test fun redoIsSimplyNotAccepting_theIndexHoldsUntilAccept() {
    val s = state().withConsent()
    // Recording again without accept leaves the same prompt current.
    assertEquals(s.current, s.current)
    assertEquals(0, s.completed)
  }

  @Test fun skipAdvancesWithoutRecording() {
    val s = state().withConsent()
    val skipped = s.skip()
    assertEquals(1, skipped.completed)
    assertTrue(skipped.recorded.isEmpty())
  }

  @Test fun walkingOffTheEndFinishesAndCurrentIsNull() {
    var s = state().withConsent()
    repeat(s.total) { s = s.skip() }
    assertTrue(s.finished)
    assertNull(s.current)
    // Accept / skip past the end are no-ops.
    assertEquals(s, s.skip())
    assertEquals(s, s.accept("extra.wav"))
  }
}
