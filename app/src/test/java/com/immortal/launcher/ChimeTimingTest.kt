/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** Chimes are left out in a call, under an alarm and when their time has passed. Players and voices are inert doubles. */
class ChimeTimingTest {
  private val device = AlarmTestDevice()
  private val realLater = ChimeCues.later
  private val waiting = mutableListOf<Pair<Long, () -> Unit>>()
  private val voiceReady = mutableListOf<TextToSpeech.OnInitListener>()

  @Before fun setUp() {
    reset()
    ChimeCues.later = { delayMs, block -> waiting += delayMs to block }
  }

  @After fun tearDown() {
    reset()
    ChimeCues.later = realLater
  }

  private fun reset() {
    CallNow.flow.value = CallState()
    DreamPolicy.inStockHandoff = false
    DreamPolicy.bridgeAt = 0L
  }

  /** What was made to sound: one player per sound, one engine per spoken line. */
  private class Heard(private val players: () -> List<MediaPlayer>, private val engines: () -> List<TextToSpeech>) {
    val sounds: Int get() = players().size
    val voices: Int get() = engines().size
    val spoken: Int get() = engines().sumOf { e -> Mockito.mockingDetails(e).invocations.count { it.method.name == "speak" } }
  }

  private fun portal(vararg settings: Pair<String, Any?>, block: AlarmTestDevice.(Heard) -> Unit): Unit = device.use {
    put("immortal_chime", "quiet_hours_on" to false, "volume" to 70, "hourly_chime_on" to true, *settings)
    Mockito.mockConstruction(AudioAttributes.Builder::class.java,
        Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)) { b, _ ->
      `when`(b.build()).thenReturn(Mockito.mock(AudioAttributes::class.java))
    }.use {
      Mockito.mockConstruction(MediaPlayer::class.java).use { players ->
        Mockito.mockConstruction(Bundle::class.java).use {
          Mockito.mockConstruction(TextToSpeech::class.java) { _, made ->
            voiceReady += made.arguments()[1] as TextToSpeech.OnInitListener
          }.use { engines -> block(Heard({ players.constructed() }, { engines.constructed() })) }
        }
      }
    }
  }

  /** Delivers the hourly alarm, [lateMs] after its time; null: armed by a version that didn't say when. */
  private fun AlarmTestDevice.hour(lateMs: Long? = 0L) {
    armed.clear()
    val intent = Mockito.mock(Intent::class.java)
    `when`(intent.action).thenReturn(ChimeScheduler.ACTION_HOURLY)
    `when`(intent.getLongExtra(AlarmLateness.EXTRA_DUE, 0L))
        .thenReturn(if (lateMs == null) 0L else System.currentTimeMillis() - lateMs)
    ChimeReceiver().onReceive(context, intent)
    assertEquals("the next hour is armed, silent or not", ChimeScheduler.ACTION_HOURLY, armed[ChimeScheduler.RC_HOURLY]?.action)
  }

  private fun beginCall() {
    CallNow.flow.value = CallMachine.reduce(CallState(),
        CallEvent.Dial("call", CallContact("kitchen", "Kitchen"), CallKind.CALL, video = true, now = 1_000L)).state
  }

  @Test fun aCueIsTooLateAfterTwoMinutes() {
    val due = 1_000_000_000L
    assertFalse(ChimeCues.tooLate(due, due))
    assertFalse(ChimeCues.tooLate(due, due + 119_000L))
    assertFalse(ChimeCues.tooLate(due, due + 120_000L))
    assertTrue(ChimeCues.tooLate(due, due + 121_000L))
    assertFalse("the clock was set back a little", ChimeCues.tooLate(due, due - 5_000L))
    assertFalse("armed by an older version", ChimeCues.tooLate(0L, due))
  }

  @Test fun onTimeItChimesThenSpeaks() = portal("spoken_time_on" to true) { heard ->
    hour()
    assertEquals(1, heard.sounds)
    assertEquals(listOf(1_400L), waiting.map { it.first })
    waiting.single().second()
    voiceReady.single().onInit(TextToSpeech.SUCCESS)
    assertEquals(1, heard.spoken)
  }

  @Test fun aPassedHourIsSilent() = portal("spoken_time_on" to true) { heard ->
    hour(lateMs = 17 * 60_000L)
    assertEquals(0, heard.sounds)
    assertTrue(waiting.isEmpty())
  }

  @Test fun anAlarmArmedByAnOlderVersionStillChimes() = portal { heard ->
    hour(lateMs = null)
    assertEquals(1, heard.sounds)
  }

  @Test fun aCallKeepsTheHourSilentAndTheNextOneChimes() = portal("spoken_time_on" to true) { heard ->
    beginCall()
    hour()
    assertEquals(0, heard.sounds)
    assertTrue(waiting.isEmpty())
    CallNow.flow.value = CallState()
    hour()
    assertEquals(1, heard.sounds)
  }

  @Test fun anotherAppsCallKeepsItSilent() = portal { heard ->
    val audio = Mockito.mock(AudioManager::class.java)
    `when`(context.getSystemService(AudioManager::class.java)).thenReturn(audio)
    for (mode in listOf(AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_RINGTONE)) {
      `when`(audio.mode).thenReturn(mode)
      hour()
      assertEquals("mode $mode", 0, heard.sounds)
    }
    `when`(audio.mode).thenReturn(AudioManager.MODE_NORMAL)
    hour()
    assertEquals(1, heard.sounds)
  }

  @Test fun aHandoffToMetaCallsKeepsItSilentUntilItIsStale() = portal { heard ->
    DreamPolicy.inStockHandoff = true
    DreamPolicy.bridgeAt = System.currentTimeMillis()
    hour()
    assertEquals(0, heard.sounds)
    DreamPolicy.bridgeAt = 1L
    hour()
    assertEquals(1, heard.sounds)
  }

  @Test fun aCallThatCannotBeReadCountsAsOne() = portal { heard ->
    `when`(context.getSystemService(AudioManager::class.java)).thenThrow(IllegalStateException("no audio service"))
    hour()
    assertEquals(0, heard.sounds)
  }

  @Test fun aRingingAlarmKeepsItSilent() = portal { heard ->
    AlarmRinging.started(MoreAlarms.MAIN_ID, "Wake up")
    hour()
    assertEquals(0, heard.sounds)
  }

  @Test fun quietHoursKeepItSilent() {
    val now = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
    portal("quiet_hours_on" to true, "quiet_start_min" to Math.floorMod(now - 60, 1440),
        "quiet_end_min" to Math.floorMod(now + 60, 1440)) { heard ->
      hour()
      assertEquals(0, heard.sounds)
    }
  }

  @Test fun aCallAfterTheChimeKeepsTheTimeUnspoken() = portal("spoken_time_on" to true) { heard ->
    hour()
    beginCall()
    waiting.single().second()
    assertEquals(0, heard.voices)
  }

  @Test fun aCallWhileTheVoiceGetsReadyKeepsTheTimeUnspoken() = portal("spoken_time_on" to true) { heard ->
    hour()
    waiting.single().second()
    assertEquals(1, heard.voices)
    beginCall()
    voiceReady.single().onInit(TextToSpeech.SUCCESS)
    assertEquals(0, heard.spoken)
  }

  @Test fun theSunTonesFollowTheSameRules() = portal("golden_hour_on" to true) { heard ->
    val now = Calendar.getInstance()
    for (sunrise in listOf(true, false)) {
      ChimeCues.goldenHour(context, sunrise, now.timeInMillis - 121_000L, now)
      beginCall()
      ChimeCues.goldenHour(context, sunrise, now.timeInMillis, now)
      CallNow.flow.value = CallState()
    }
    assertEquals(0, heard.sounds)
    ChimeCues.goldenHour(context, sunrise = true, dueMs = now.timeInMillis - 119_000L, now = now)
    ChimeCues.goldenHour(context, sunrise = false, dueMs = now.timeInMillis, now = now)
    assertEquals(2, heard.sounds)
  }

  @Test fun everyArmedCueCarriesItsTime() = portal {
    ChimeScheduler.rearmHourly(context)
    val hourly = armed.getValue(ChimeScheduler.RC_HOURLY)
    Mockito.verify(hourly.intent).putExtra(AlarmLateness.EXTRA_DUE, hourly.atMs)
  }

  @Test fun aNoteInACallComesWithoutItsChime() = portal { heard ->
    val before = HomeNoteStore.chimedAt.value
    try {
      HomeNoteStore.chimedAt.value = 0L
      beginCall()
      ShareFeature.chimeIfAllowed(context)
      assertEquals(0, heard.sounds)
      assertEquals("no bubble for a chime nobody heard", 0L, HomeNoteStore.chimedAt.value)
      CallNow.flow.value = CallState()
      ShareFeature.chimeIfAllowed(context)
      assertEquals(1, heard.sounds)
      assertTrue(HomeNoteStore.chimedAt.value > 0L)
    } finally { HomeNoteStore.chimedAt.value = before }
  }
}
