/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.Closeable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnouncementQueueTest {
  private class FakePort : AnnouncementQueue.Port {
    var time = 0L
    var refusal: SpeakResult? = null
    var soundFree = true
    val log = ArrayList<String>()
    val timers = ArrayList<Pair<Long, () -> Unit>>()
    var done: ((Boolean) -> Unit)? = null
    var endAtOnce = false
    override fun now() = time
    override fun refusal() = refusal
    override fun hold(): Closeable? = if (!soundFree) null else { log += "hold"; Closeable { log += "release" } }
    override fun speak(text: String, volume: Float, done: (Boolean) -> Unit): () -> Unit {
      log += "say $text"
      this.done = done
      if (endAtOnce) done(true)
      return { log += "silence"; done(false) }
    }
    var pingUntil = 0L
    override fun pingLeftMs() = (pingUntil - time).coerceAtLeast(0L)
    override fun later(delayMs: Long, block: () -> Unit) { timers += time + delayMs to block }
    fun advance(ms: Long) {
      time += ms
      timers.filter { it.first <= time }.forEach { timers.remove(it); it.second() }
    }
  }

  private val port = FakePort()
  private val queue = AnnouncementQueue(port)
  private fun say(text: String) = queue.offer(text, 1f)

  @Test fun oneIsSpokenAndTheSoundIsGivenBackAfterTheEcho() {
    assertEquals(SpeakResult.QUEUED, say("a"))
    port.done!!(true)
    assertEquals("the room still rings", listOf("hold", "say a"), port.log)
    port.advance(AnnouncementQueue.TAIL_MS)
    assertEquals(listOf("hold", "say a", "release"), port.log)
    assertEquals("spoken", queue.lastEnd)
  }

  @Test fun waitingOnesFollowInOrderUnderOneHold() {
    say("a"); say("b"); say("c")
    repeat(3) { port.done!!(true) }
    port.advance(AnnouncementQueue.TAIL_MS)
    assertEquals(listOf("hold", "say a", "say b", "say c", "release"), port.log)
  }

  @Test fun theNewestIsRefusedWhenEnoughAreWaiting() {
    repeat(1 + AnnouncementQueue.MAX_WAITING) { assertEquals(SpeakResult.QUEUED, say("$it")) }
    assertEquals(SpeakResult.QUEUE_FULL, say("late"))
  }

  @Test fun aMinuteHoldsOnlySoMany() {
    port.endAtOnce = true
    repeat(AnnouncementQueue.MAX_PER_WINDOW) { assertEquals(SpeakResult.QUEUED, say("$it")) }
    assertEquals(SpeakResult.RATE_LIMITED, say("more"))
    port.advance(AnnouncementQueue.RATE_WINDOW_MS)
    assertEquals(SpeakResult.QUEUED, say("later"))
  }

  @Test fun aRefusalSpeaksNothingAndDoesNotCount() {
    port.refusal = SpeakResult.IN_CALL
    repeat(20) { assertEquals(SpeakResult.IN_CALL, say("a")) }
    port.refusal = null
    port.soundFree = false
    assertEquals(SpeakResult.AUDIO_BUSY, say("a"))
    port.soundFree = true
    assertEquals(SpeakResult.VOLUME_OFF, queue.offer("a", 0f))
    assertTrue(port.log.isEmpty())
    assertEquals(SpeakResult.QUEUED, say("a"))
  }

  @Test fun waitingOnesAreDroppedWhenTheirTurnIsForbiddenOrTooLate() {
    say("a"); say("b")
    port.refusal = SpeakResult.QUIET_HOURS
    port.done!!(true)
    assertFalse(queue.speaking)
    port.refusal = null
    port.advance(AnnouncementQueue.TAIL_MS)
    say("c"); say("d")
    port.time += AnnouncementQueue.MAX_AGE_MS + 1
    port.done!!(true)
    assertEquals(listOf("hold", "say a", "release", "hold", "say c"), port.log)
  }

  @Test fun stopSilencesForgetsAndReleasesAtOnce() {
    say("a"); say("b")
    assertTrue(queue.stop())
    assertEquals(listOf("hold", "say a", "silence", "release"), port.log)
    assertEquals(0, queue.waitingCount)
    assertEquals("stopped", queue.lastEnd)
    assertFalse(queue.stop())
    port.advance(AnnouncementQueue.MAX_SPEECH_MS)
    assertEquals("old timers do nothing", 4, port.log.size)
  }

  @Test fun aSilentEngineIsGivenUpOnAndTheNextOneSpeaks() {
    say("a"); port.time += 1_000; say("b")
    port.advance(AnnouncementQueue.MAX_SPEECH_MS)
    assertEquals(listOf("hold", "say a", "silence", "say b"), port.log)
    assertEquals("timed_out", queue.lastEnd)
  }

  /** Each message to an engine that never reports back would pause "Hey Jarvis" for the full limit. */
  @Test fun twoTimeoutsInARowPauseSpeechForTenMinutesUntilOneSucceeds() {
    fun timeOut() { assertEquals(SpeakResult.QUEUED, say("a")); port.advance(AnnouncementQueue.MAX_SPEECH_MS) }
    timeOut()
    say("fine"); port.done!!(true)
    timeOut()
    assertEquals("a success in between clears the first", SpeakResult.QUEUED, say("b")); say("waiting")
    port.advance(AnnouncementQueue.MAX_SPEECH_MS)
    assertFalse("the one waiting is not tried either", "say waiting" in port.log)
    assertEquals(SpeakResult.ENGINE_PAUSED, say("c"))
    port.advance(EngineTrust.PAUSE_MS - 1)
    assertEquals(SpeakResult.ENGINE_PAUSED, say("c"))
    port.advance(1)
    timeOut()
    assertEquals("still failing: paused again at once", SpeakResult.ENGINE_PAUSED, say("d"))
    port.advance(EngineTrust.PAUSE_MS)
    say("e"); port.done!!(true)
    timeOut()
    assertEquals("cleared by one success", SpeakResult.QUEUED, say("f"))
    assertEquals(SpeakResult.ENGINE_PAUSED, SpeechVoice(SpeechVoice.State.PAUSED).refusal)
  }

  @Test fun aChimeIsLetThroughFirstAndCanStillBeStopped() {
    assertEquals(SpeakResult.QUEUED, queue.offer("a", 1f, delayMs = 1_300))
    assertEquals(listOf("hold"), port.log)
    port.advance(1_300)
    assertEquals(listOf("hold", "say a"), port.log)
    queue.stop()
    queue.offer("b", 1f, delayMs = 1_300)
    queue.stop()
    port.advance(1_300)
    assertFalse("say b" in port.log)
  }

  @Test fun wordsWaitForACriticalPingAndTheirChimeStillComesFirst() {
    port.pingUntil = 5_800
    queue.offer("a", 1f, delayMs = 1_300)
    port.advance(5_800); port.advance(1_299)
    assertEquals(listOf("hold"), port.log)
    port.advance(1)
    assertEquals(listOf("hold", "say a"), port.log)
    port.advance(AnnouncementQueue.MAX_SPEECH_MS - 1_301)
    assertTrue("the ping doesn't shorten its time", queue.speaking)
    port.advance(1)
    assertEquals("timed_out", queue.lastEnd)
  }

  @Test fun aPingThatStartsDuringTheChimeHoldsTheWordsAndStoppingForgetsThem() {
    queue.offer("a", 1f, delayMs = 1_300)
    port.pingUntil = 6_000
    port.advance(1_300)
    assertEquals(listOf("hold"), port.log)
    queue.stop()
    port.advance(6_000)
    assertFalse("say a" in port.log)
  }

  @Test fun theReasonIsTheOneThatMattersMost() {
    val clear = SpeechFacts(false, false, false, false, false, 5)
    assertNull(clear.refusal())
    assertEquals(SpeakResult.IN_CALL, SpeechFacts(true, true, true, true, true, 0).refusal())
    assertEquals(SpeakResult.QUIET_HOURS, clear.copy(quietHours = true, jarvisBusy = true).refusal())
    assertEquals(SpeakResult.DO_NOT_DISTURB, clear.copy(doNotDisturb = true).refusal())
    assertEquals(SpeakResult.MIC_BUSY, clear.copy(micClaimed = true).refusal())
    assertEquals(SpeakResult.JARVIS_BUSY, clear.copy(jarvisBusy = true).refusal())
    assertEquals(SpeakResult.VOLUME_OFF, clear.copy(streamVolume = 0).refusal())
  }

  @Test fun textIsOneShortLine() {
    assertEquals(SpeechText("Dinner is ready", false), SpeechText.of("  Dinner\n\tis \u0000 ready "))
    assertNull(SpeechText.of(" \n\u0007 "))
    val long = SpeechText.of("word ".repeat(200))!!
    assertTrue(long.truncated && long.text.length <= SpeechText.MAX_CHARS && long.text.endsWith("word"))
    assertEquals(SpeechText.MAX_CHARS, SpeechText.of("x".repeat(5_000))!!.text.length)
    assertFalse(SpeechText.of("y".repeat(SpeechText.MAX_CHARS))!!.truncated)
  }

  @Test fun aPortalWithoutAVoiceSaysSo() {
    val ok = SpeechVoice.judge("e", 0, chosenVoiceInstalled = false, offlineVoices = 1, language = "en-US")
    assertNull(ok.refusal)
    assertEquals("Voice ready. 1 offline voice on this Portal.", ok.summary)
    assertEquals(SpeakResult.NO_VOICE, SpeechVoice.judge("e", -2, false, 0, "ro-RO").refusal)
    assertNull("a voice chosen in Sounds is enough", SpeechVoice.judge("e", -2, true, 3, "ro-RO").refusal)
    assertEquals(SpeakResult.NO_ENGINE, SpeechVoice(SpeechVoice.State.NO_ENGINE).refusal)
    assertEquals(SpeakResult.ENGINE_STUCK, SpeechVoice(SpeechVoice.State.NOT_ANSWERING).refusal)
  }
}
