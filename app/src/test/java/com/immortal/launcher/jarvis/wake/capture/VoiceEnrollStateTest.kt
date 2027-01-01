/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import com.immortal.launcher.jarvis.wake.SpeakerEnroll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Siri-style "Hey Jarvis" ×5 flow ([VoiceEnrollState]) and whose voice can be taught ([VoiceChoices]). */
class VoiceEnrollStateTest {
  @Test fun theMicrophoneIsHeldFromTheFirstTakeUntilTheVoiceIsSaved() =
      assertEquals(listOf(EnrollPhase.LISTENING, EnrollPhase.CHECKING, EnrollPhase.RETRY),
          EnrollPhase.values().filter { VoiceEnrollState(phase = it).holdsMic })

  private val sam = VoiceSpeaker.ofPerson("p1", "Sam")
  private fun ok(i: Int) = SpeakerEnroll.Take.Accepted(FloatArray(3) { i.toFloat() }, 0.8f)

  @Test fun asksForFivePhrasesWithProgress() {
    var s = VoiceEnrollState().start(sam)
    assertEquals("Say “Hey Jarvis” — 1 of 5", s.prompt)
    assertEquals(0, s.progress)
    for (i in 1..4) {
      s = s.checking().judged(ok(i))
      assertEquals(EnrollPhase.LISTENING, s.phase)
      assertEquals("Say “Hey Jarvis” — ${i + 1} of 5", s.prompt)
      assertEquals(i, s.progress)
    }
    s = s.checking().judged(ok(5))
    assertEquals(EnrollPhase.SAVING, s.phase)
    assertEquals(5, s.windows.size)
    val done = s.saved(true)
    assertEquals(EnrollPhase.DONE, done.phase)
    assertTrue("windows are dropped once saved", done.windows.isEmpty())
  }

  @Test fun aRefusedTakeAsksForTheSameTakeAgain() {
    var s = VoiceEnrollState().start(sam).checking().judged(ok(1)).checking()
        .judged(SpeakerEnroll.Take.NotHeard(0.1f))
    assertEquals(EnrollPhase.RETRY, s.phase)
    assertEquals(RetryReason.NOT_HEARD, s.retry)
    assertEquals("Say “Hey Jarvis” — 2 of 5", s.prompt)
    s = s.again()
    assertEquals(EnrollPhase.LISTENING, s.phase)
    assertNull(s.retry)
    assertEquals(RetryReason.SILENT, VoiceEnrollState().start(sam).checking().judged(SpeakerEnroll.Take.Silent).retry)
    assertEquals(RetryReason.MIC, VoiceEnrollState().start(sam).micFailed().retry)
  }

  @Test fun judgementsOutsideCheckingAreIgnored() {
    val s = VoiceEnrollState().start(sam)
    assertTrue(s.judged(ok(1)) === s)
  }

  @Test fun cancellingDiscardsEverything() {
    val s = VoiceEnrollState().start(sam).checking().judged(ok(1)).cancel()
    assertEquals(EnrollPhase.HOME, s.phase)
    assertTrue(s.windows.isEmpty())
    assertNull(s.speaker)
  }

  @Test fun choicesPutTheRecognisedPersonFirst() {
    val c = VoiceChoices.of("p2", listOf("p1" to "Sam", "p2" to "Alex", "p1" to "Sam"))
    assertEquals(VoiceSpeaker("who:p2", "Alex"), c.me)
    assertEquals(listOf("who:p2", "who:p1"), c.all.map { it.id })
  }

  @Test fun choicesWithoutRecognitionKeepTheHousehold() {
    val c = VoiceChoices.of(null, listOf("p1" to "Sam", "p2" to "Alex"))
    assertNull(c.me)
    assertEquals(listOf("who:p1", "who:p2"), c.all.map { it.id })
  }

  @Test fun noHouseholdMeansOneOwnerProfile() {
    val c = VoiceChoices.of(null, emptyList())
    assertEquals(listOf(VoiceSpeaker(VoiceChoices.OWNER_ID, "")), c.all)
    assertEquals(c.all[0], c.me)
  }
}
