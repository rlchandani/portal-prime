/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.AudioRecordingConfiguration
import android.util.Log
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** Other apps go quiet under an alarm, a timer or a critical ping, always come back, and never affect the sound itself. */
class LowerOthersTest {
  private val real = LowerOthers.ask
  private val holds = mutableListOf<Asked>()

  private class Asked(val maxMs: Long) { var released = 0 }

  @Before fun record() {
    LowerOthers.ask = { _, maxMs -> Asked(maxMs).also { holds += it }.let { asked -> LowerOthers.Hold { asked.released++ } } }
  }

  @After fun restore() { LowerOthers.ask = real }

  // --- The rules -------------------------------------------------------------

  /** A clock and the audio system's list of who has others lowered. */
  private class Room {
    var nowMs = 0L
    val lowering = mutableListOf<Any>()
    val log = mutableListOf<String>()
    private val due = mutableListOf<Pair<Long, () -> Unit>>()

    fun audio(inCall: () -> Boolean = { false }, ask: () -> Unit = {}) = object : LowerOthers.Audio {
      override fun inCall() = inCall()
      override fun ask() { lowering += this; log += "ask"; ask.invoke() }
      override fun giveBack() { lowering -= this; log += "back" }
    }

    fun hold(audio: LowerOthers.Audio = audio(), maxMs: Long? = 1_000L) =
        LowerOthers.hold(audio, maxMs) { delayMs, block -> due += nowMs + delayMs to block }

    fun advance(ms: Long = 0L) {
      nowMs += ms
      while (true) {
        val next = due.filter { it.first <= nowMs }.minByOrNull { it.first } ?: return
        due.remove(next); next.second()
      }
    }
  }

  private fun room(block: Room.() -> Unit) = Mockito.mockStatic(Log::class.java).use { Room().block() }

  @Test fun othersComeBackOnceWhenTheSoundEnds() = room {
    val hold = hold()
    assertTrue("nothing runs on the ringing thread", log.isEmpty())
    advance(100)
    assertEquals(1, lowering.size)
    hold.release(); hold.release(); advance(); advance(5_000)
    assertEquals(listOf("ask", "back"), log)
  }

  @Test fun othersComeBackByThemselvesWhenNobodyEndsIt() = room {
    hold(); advance(999)
    assertEquals(1, lowering.size)
    advance(1)
    assertTrue(lowering.isEmpty())
  }

  @Test fun aCameraHoldsOthersForAsLongAsItIsWatched() = room {
    val hold = hold(maxMs = null)
    advance(24 * 3_600_000L)
    assertEquals(1, lowering.size)
    hold.release(); advance()
    assertTrue(lowering.isEmpty())
  }

  @Test fun aFailedRequestIsGivenBackToo() = room {
    val hold = hold(audio(ask = { throw IllegalStateException("audio server gone") }))
    advance(); hold.release(); advance()
    assertEquals(listOf("ask", "back"), log)
  }

  @Test fun aCallIsNeverDisturbed() = room {
    hold(audio(inCall = { true })).release(); advance(5_000)
    hold(audio(inCall = { throw SecurityException("unreadable") })).release(); advance(5_000)
    assertTrue("$log", log.isEmpty())
  }

  @Test fun anAlarmThatOutlastsACallLowersOthersOnceItIsOver() = room {
    var call = true
    val alarm = hold(audio(inCall = { call }), maxMs = 60_000L)
    repeat(10) { advance(1_000) }
    assertTrue("not during the call: $log", log.isEmpty())
    call = false
    repeat(10) { advance(1_000) }
    assertEquals(listOf("ask"), log)
    alarm.release(); advance()
    assertEquals(listOf("ask", "back"), log)
  }

  @Test fun anAlarmThatEndsDuringACallAsksNothingAfterIt() = room {
    var call = true
    val stopped = hold(audio(inCall = { call }), maxMs = 60_000L)
    hold(audio(inCall = { call }), maxMs = 3_000L)
    advance(1_000); stopped.release()
    repeat(5) { advance(1_000) }
    call = false
    repeat(5) { advance(1_000) }
    assertTrue("$log", log.isEmpty())
  }

  @Test fun withTwoSoundsOthersStayLowUntilBothAreOver() = room {
    val alarm = hold(maxMs = 10_000L)
    val ping = hold(maxMs = 500L)
    advance(500)
    assertEquals("the alarm still sounds", 1, lowering.size)
    ping.release(); advance()
    assertEquals(1, lowering.size)
    alarm.release(); advance()
    assertTrue(lowering.isEmpty())
  }

  @Test fun aSoundThatEndsBeforeItsRequestRanLeavesNothingBehind() = room {
    hold().release(); advance(5_000)
    assertTrue(lowering.isEmpty())
  }

  @Test fun aBrokenAudioServiceNeverReachesTheSound() = Mockito.mockStatic(Log::class.java).use {
    LowerOthers.ask = { _, _ -> throw IllegalStateException("no service") }
    LowerOthers.during(Mockito.mock(android.content.Context::class.java), 1_000L).release()
    val real = LowerOthers.askToPause
    LowerOthers.askToPause = { throw IllegalStateException("no service") }
    try { LowerOthers.pausing(Mockito.mock(android.content.Context::class.java)).release() } finally { LowerOthers.askToPause = real }
  }

  // --- What Android is asked -------------------------------------------------

  /** One request without it is enough for Android to turn down the whole app, a ringing alarm included. */
  @Test fun noFocusRequestLetsAnotherAppTurnOurSoundsDown() {
    val asking = java.io.File("src/main/java").walkTopDown().filter { it.extension == "kt" }
        .associate { it.name to it.readText() }.filterValues { "AudioFocusRequest.Builder(" in it }
    assertTrue(asking.size >= 4)
    asking.forEach { (name, source) ->
      assertEquals(name, source.split("AudioFocusRequest.Builder(").size, source.split(".setWillPauseWhenDucked(true)").size)
    }
  }

  @Test fun androidIsAskedToDuckNotToPauseAndALossDoesNothing() = Mockito.mockStatic(Log::class.java).use {
    val gains = mutableListOf<Any?>()
    val listeners = mutableListOf<AudioManager.OnAudioFocusChangeListener>()
    val request = Mockito.mock(AudioFocusRequest::class.java)
    sounds {
      Mockito.mockConstruction(AudioFocusRequest.Builder::class.java,
          Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)) { b, made ->
        gains += made.arguments()[0]
        `when`(b.setOnAudioFocusChangeListener(Mockito.any())).thenAnswer { listeners += it.getArgument<AudioManager.OnAudioFocusChangeListener>(0); b }
        `when`(b.build()).thenReturn(request)
      }.use { builders ->
        val manager = Mockito.mock(AudioManager::class.java)
        `when`(manager.requestAudioFocus(request)).thenReturn(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        val first = LowerOthers.AndroidAudio(manager)
        first.ask(); first.giveBack()
        LowerOthers.AndroidAudio(manager).ask()
        Mockito.verify(manager).abandonAudioFocusRequest(request)
        assertEquals(List(2) { AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK }, gains)
        LowerOthers.AndroidAudio(manager, LowerOthers.Wish.PAUSE).ask()
        assertEquals("a camera pauses music, and only for now", AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, gains.last())
        assertNotSame("two sounds are two clients to Android", listeners[0], listeners[1])
        builders.constructed().forEach { b ->
          Mockito.verify(b, Mockito.never()).setAcceptsDelayedFocusGain(Mockito.anyBoolean())
          Mockito.verify(b).setWillPauseWhenDucked(true)
        }
        Mockito.clearInvocations(manager)
        listeners[0].onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        Mockito.verifyNoInteractions(manager)
      }
    }
  }

  @Test fun aCallIsReadFromTheModeOrItsMicrophone() {
    val manager = Mockito.mock(AudioManager::class.java)
    val audio = LowerOthers.AndroidAudio(manager)
    `when`(manager.activeRecordingConfigurations).thenReturn(emptyList())
    assertFalse(audio.inCall())
    `when`(manager.mode).thenReturn(AudioManager.MODE_IN_COMMUNICATION)
    assertTrue(audio.inCall())
    `when`(manager.mode).thenReturn(AudioManager.MODE_NORMAL)
    val mic = Mockito.mock(AudioRecordingConfiguration::class.java)
    `when`(mic.clientAudioSource).thenReturn(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
    `when`(manager.activeRecordingConfigurations).thenReturn(listOf(mic))
    assertTrue(audio.inCall())
    `when`(mic.clientAudioSource).thenReturn(MediaRecorder.AudioSource.VOICE_RECOGNITION)
    assertFalse("the wake word's own microphone is no call", audio.inCall())
  }

  // --- Who asks --------------------------------------------------------------

  /** Audio classes as inert doubles; [write] is how much of an alarm's sound the track takes. */
  private fun sounds(write: (Int) -> Int = { it }, block: (List<AudioTrack>) -> Unit) {
    Mockito.mockConstruction(AudioAttributes.Builder::class.java,
        Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)) { b, _ ->
      `when`(b.build()).thenReturn(Mockito.mock(AudioAttributes::class.java))
    }.use {
      Mockito.mockConstruction(AudioFormat.Builder::class.java,
          Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)) { b, _ ->
        `when`(b.build()).thenReturn(Mockito.mock(AudioFormat::class.java))
      }.use {
        Mockito.mockConstruction(MediaPlayer::class.java).use {
          Mockito.mockConstruction(AudioTrack::class.java) { t, _ ->
            `when`(t.write(Mockito.any(ShortArray::class.java), Mockito.anyInt(), Mockito.anyInt()))
                .thenAnswer { write(it.getArgument(2)) }
          }.use { block(it.constructed()) }
        }
      }
    }
  }

  private fun portal(write: (Int) -> Int = { it }, block: AlarmTestDevice.(List<AudioTrack>) -> Unit) =
      AlarmTestDevice().use { sounds(write) { tracks -> block(tracks) } }

  @Test fun anAlarmLowersOthersUntilItIsStopped() = portal {
    try {
      AlarmSound.start(context)
      assertEquals(listOf(AlarmSound.AUTO_SILENCE_MS + 5_000L), holds.map { it.maxMs })
      assertEquals(0, holds[0].released)
    } finally { AlarmSound.stop(context) }
    assertEquals(1, holds[0].released)
    AlarmSound.stop(context)
    assertEquals(1, holds[0].released)
  }

  @Test fun aSecondAlarmLowersOthersForItsOwnFullTime() = portal {
    try {
      AlarmSound.start(context); AlarmSound.start(context)
      assertEquals(listOf(1, 0), holds.map { it.released })
    } finally { AlarmSound.stop(context) }
    assertEquals(listOf(1, 1), holds.map { it.released })
  }

  @Test fun anAlarmThatCannotSoundLowersNothing() = portal(write = { 0 }) {
    try { AlarmSound.start(context) } finally { AlarmSound.stop(context) }
    try { TimerAlarm.start(context) } finally { TimerAlarm.stop(context) }
    assertTrue(holds.isEmpty())
  }

  @Test fun anAlarmRingsWhateverTheAudioServiceSays() = portal { tracks ->
    LowerOthers.ask = { _, _ -> throw IllegalStateException("no service") }
    try {
      AlarmSound.start(context)
      assertTrue(AlarmSound.isRinging)
      Mockito.verify(tracks.single()).play()
      Mockito.verify(tracks.single(), Mockito.never()).stop()
    } finally { AlarmSound.stop(context) }
  }

  @Test fun aTimerAlarmLowersOthersUntilItIsStopped() = portal {
    try {
      TimerAlarm.start(context); TimerAlarm.start(context)
      assertEquals(listOf(65_000L), holds.map { it.maxMs })
      assertEquals(0, holds[0].released)
    } finally { TimerAlarm.stop(context) }
    assertEquals(1, holds[0].released)
  }

  @Test fun aHouseholdTimerLowersOthersForItsRingsAndItsName() = portal {
    TimerRingSound.play(context, "Pasta")
    assertEquals(listOf(TimerRingSound.LENGTH_MS), holds.map { it.maxMs })
  }

  @Test fun aCriticalPingLowersOthersForAsLongAsItSounds() = portal {
    val messages = CriticalAnswers.silenceMessages
    CriticalAnswers.silenceMessages = {}
    try { ControlCenterBanners.ping(context, chimeVolume = 0) } finally {
      CriticalAnswers.silenceMessages = messages
      CriticalPing.household.sounding(0L)
    }
    assertEquals(listOf(5_800L), holds.map { it.maxMs })
  }

  @Test fun chimesAndOrdinaryPingsLeaveOthersAlone() = portal {
    put("immortal_chime", "volume" to 70)
    ChimePlayer.playChime(context)
    ChimePlayer.playPing(context)
    ChimePlayer.playSunsetTone(context)
    assertTrue(holds.isEmpty())
  }
}
