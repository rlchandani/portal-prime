/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.media.AudioManager
import android.media.MediaRecorder
import com.immortal.launcher.RoomLookFixtures.at
import com.immortal.launcher.RoomLookFixtures.mark
import com.immortal.launcher.RoomLookFixtures.nights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** From the running app to the facts: what each reading means, and that an unreadable one refuses. */
class RoomLookFactsReaderTest {
  private val noon = at("12:00")
  private val wake = MediaRecorder.AudioSource.VOICE_RECOGNITION
  private val call = MediaRecorder.AudioSource.VOICE_COMMUNICATION

  /** Everything as it must be for a picture; a test changes one reading. */
  private class Fake : RoomLookSource {
    var granted: () -> Boolean? = { true }
    var interactive: () -> Boolean? = { true }
    var dreaming: () -> Boolean? = { false }
    var brightness: () -> Int? = { 80 }
    var callBusy: () -> Boolean? = { false }
    var mode: () -> Int? = { AudioManager.MODE_NORMAL }
    var recordings: () -> List<Int>? = { emptyList() }
    var engaged: () -> Boolean? = { false }
    var listening: () -> Boolean? = { false }
    var interrupted: () -> Boolean? = { false }
    var kids: () -> Boolean? = { false }
    var guest: () -> Boolean? = { false }
    var pausedUntil: () -> Long? = { 0L }
    var quiet: () -> RoomLookQuiet? = { nights }
    var mark: () -> String? = { RoomLookFixtures.mark }
    override fun cameraGranted() = granted()
    override fun interactive() = interactive.invoke()
    override fun dreaming() = dreaming.invoke()
    override fun brightnessPercent() = brightness()
    override fun callBusy() = callBusy.invoke()
    override fun audioMode() = mode()
    override fun recordings() = recordings.invoke()
    override fun wakeEngaged() = engaged()
    override fun wakeListening() = listening()
    override fun interrupted() = interrupted.invoke()
    override fun kids() = kids.invoke()
    override fun guest() = guest.invoke()
    override fun pausedUntilMs() = pausedUntil()
    override fun quiet() = quiet.invoke()
    override fun haMark() = mark()
  }

  private fun read(front: () -> Boolean = { true }, window: () -> Float = { -1f }, change: Fake.() -> Unit = {}): RoomLookFacts =
      RoomLookFactsReader(Fake().apply(change), front, window, RoomLookMicWatch()).read(1_000L, noon.wallMs)

  private fun why(facts: RoomLookFacts): RoomLookRefusal? = RoomLookPolicy.testRefusal(noon, facts)

  @Test fun aPortalAtRestAllowsAPicture() {
    val facts = read()
    assertNull(why(facts))
    assertEquals(mark, facts.haMark)
    assertEquals(nights, facts.quiet)
  }

  @Test fun eachReadingRefusesForItsOwnReason() {
    val cases = listOf<Pair<RoomLookFacts, RoomLookRefusal>>(
        read { granted = { false } } to RoomLookRefusal.NO_CAMERA_PERMISSION,
        read(front = { false }) to RoomLookRefusal.NOT_IN_FRONT,
        read { interactive = { false } } to RoomLookRefusal.SCREEN_NOT_AWAKE,
        read { dreaming = { true } } to RoomLookRefusal.SCREEN_NOT_AWAKE,
        read { brightness = { 5 } } to RoomLookRefusal.SCREEN_DIM,
        read(window = { 0.05f }) to RoomLookRefusal.SCREEN_DIM,
        read { callBusy = { true } } to RoomLookRefusal.IN_CALL,
        read { mode = { AudioManager.MODE_IN_COMMUNICATION } } to RoomLookRefusal.IN_CALL,
        read { recordings = { listOf(call) } } to RoomLookRefusal.IN_CALL,
        read { engaged = { true } } to RoomLookRefusal.JARVIS,
        read { recordings = { listOf(wake) } } to RoomLookRefusal.JARVIS,
        read { interrupted = { true } } to RoomLookRefusal.ALARM,
        read { kids = { true } } to RoomLookRefusal.KIDS_MODE,
        read { guest = { true } } to RoomLookRefusal.GUEST_MODE,
        read { pausedUntil = { noon.wallMs + 1 } } to RoomLookRefusal.RECOGNITION_PAUSED)
    cases.forEach { (facts, expected) -> assertEquals(expected, why(facts)) }
  }

  @Test fun theWakeWordListeningAndAnOldPauseAreFine() {
    assertNull(why(read { listening = { true }; recordings = { listOf(wake) } }))
    assertNull(why(read { pausedUntil = { noon.wallMs } }))
  }

  /** Both ways of not knowing: no answer, and a service that throws. */
  @Test fun whatCannotBeReadRefuses() {
    fun <T> silent(): () -> T? = { null }
    fun <T> broken(): () -> T? = { error("service gone") }
    val cases = listOf<Pair<RoomLookFacts, RoomLookRefusal>>(
        read { granted = silent() } to RoomLookRefusal.NO_CAMERA_PERMISSION,
        read { granted = broken() } to RoomLookRefusal.NO_CAMERA_PERMISSION,
        read(front = { error("window gone") }) to RoomLookRefusal.NOT_IN_FRONT,
        read { interactive = silent() } to RoomLookRefusal.SCREEN_NOT_AWAKE,
        read { dreaming = broken() } to RoomLookRefusal.SCREEN_NOT_AWAKE,
        read { brightness = silent() } to RoomLookRefusal.SCREEN_DIM,
        read { brightness = broken() } to RoomLookRefusal.SCREEN_DIM,
        read { callBusy = broken() } to RoomLookRefusal.IN_CALL,
        read { mode = silent() } to RoomLookRefusal.IN_CALL,
        read { recordings = silent() } to RoomLookRefusal.IN_CALL,
        read { engaged = broken() } to RoomLookRefusal.JARVIS,
        read { listening = silent() } to RoomLookRefusal.JARVIS,
        read { interrupted = broken() } to RoomLookRefusal.ALARM,
        read { kids = broken() } to RoomLookRefusal.KIDS_MODE,
        read { guest = broken() } to RoomLookRefusal.GUEST_MODE,
        read { pausedUntil = silent() } to RoomLookRefusal.RECOGNITION_PAUSED,
        read { quiet = broken() } to RoomLookRefusal.QUIET_HOURS)
    cases.forEach { (facts, expected) -> assertEquals(expected, why(facts)) }
    assertNull(read { mark = broken() }.haMark)
  }
}
