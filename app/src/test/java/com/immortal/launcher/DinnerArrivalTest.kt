/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.media.AudioManager
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** From the facts of a room to the sound it makes: nobody in a call is shouted over. */
class DinnerArrivalTest {
  private val audio: AudioManager = Mockito.mock(AudioManager::class.java)
  private val context: Context = Mockito.mock(Context::class.java).also {
    `when`(it.getSystemService(AudioManager::class.java)).thenReturn(audio)
  }
  private val ours = ActiveCall("0123456789abcdef", CallContact("22222222-2222-2222-2222-222222222222", "Kitchen"),
      CallDirection.OUTGOING, CallKind.CALL, true, CallPhase.LIVE, 0L, 0L, cameraOn = false)

  @Before @After fun noCall() { CallNow.flow.value = CallState() }

  private fun heard(kind: DinnerKind = DinnerKind.PRESET, volume: Int = 50): List<String> {
    val sounds = mutableListOf<String>()
    val policy = DinnerArrival.policy(context, receive = true, speak = true,
        ChimeConfig.Settings(quietHoursOn = false, volume = volume), 0L, TimeZone.getTimeZone("UTC"), voice = { true })
    DinnerArrival.sound(DinnerDecision.decide(kind, policy), { speak -> sounds += if (speak) "lifted, voice" else "lifted" }, { sounds += "chime" })
    return sounds
  }

  @Test fun withoutACallItIsHeardEverywhere() {
    assertEquals(listOf("lifted, voice"), heard())
    assertEquals(listOf("lifted"), heard(DinnerKind.PING))
    assertEquals("however low the chime is", listOf("lifted, voice"), heard(volume = 0))
  }

  @Test fun inOurOwnCallItOnlyChimes() {
    CallNow.flow.value = CallState(call = ours)
    assertEquals(listOf("chime"), heard())
    assertEquals(listOf("chime"), heard(DinnerKind.PING))
    assertEquals(emptyList<String>(), heard(volume = 0))
  }

  @Test fun inAnotherAppsCallItOnlyChimes() {
    for (mode in listOf(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_IN_CALL, AudioManager.MODE_RINGTONE)) {
      `when`(audio.mode).thenReturn(mode)
      assertEquals("mode $mode", listOf("chime"), heard())
    }
  }
}
