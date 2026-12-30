/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** The ringtone is calculated before the call, and a call never waits for it. Nothing is played. */
class PreparedRingTest {
  private val jobs = ArrayDeque<() -> Unit>()
  private val rendered = mutableListOf<CallRingtone>()
  private var chimes = 0
  /** Runs once, in the middle of the next calculation. */
  private var meanwhile: () -> Unit = {}
  private val ring = PreparedRing(worker = { jobs.addLast(it) }, render = { tone ->
    rendered += tone
    val now = meanwhile
    meanwhile = {}
    now()
    CallingRingtones.render(tone)
  }, renderChime = { chimes++; CallingRingtones.chime() })
  private val real = CallRinger.prepared

  @After fun restore() { CallRinger.prepared = real }

  private fun work() { while (jobs.isNotEmpty()) jobs.removeFirst().invoke() }

  @Test fun everyPreparedToneHasTheSameSamples() {
    for (tone in CallRingtone.entries) {
      ring.prepare { tone }
      work()
      rendered.clear()
      assertArrayEquals(tone.name, CallingRingtones.render(tone), ring.ring(tone))
      assertEquals("nothing left to calculate", emptyList<CallRingtone>(), rendered)
    }
    assertEquals(1, chimes)
    assertArrayEquals(CallingRingtones.chime(), ring.chime())
    assertEquals(1, chimes)
  }

  @Test fun aCallBeforeItIsReadyIsCalculatedAtOnce() {
    ring.prepare { CallRingtone.MARIMBA }
    assertArrayEquals(CallingRingtones.render(CallRingtone.MARIMBA), ring.ring(CallRingtone.MARIMBA))
    assertArrayEquals(CallingRingtones.chime(), ring.chime())
    assertEquals("the worker never got a turn", 1, jobs.size)
  }

  @Test fun aCallWhileItIsBeingPreparedIsCalculatedAtOnce() {
    var heard: ShortArray? = null
    ring.prepare { CallRingtone.WIND }
    meanwhile = { heard = ring.ring(CallRingtone.WIND) }
    work()
    assertArrayEquals(CallingRingtones.render(CallRingtone.WIND), heard)
    assertEquals(2, rendered.size)
  }

  @Test fun theLastChoiceIsPreparedAndTheOneBeforeIsLetGo() {
    var chosen = CallRingtone.HEARTH
    ring.prepare { chosen }
    // Changed while the first is still being calculated.
    meanwhile = { chosen = CallRingtone.CLASSIC; ring.prepare { chosen } }
    work()
    rendered.clear()
    assertSame(ring.ring(CallRingtone.CLASSIC), ring.ring(CallRingtone.CLASSIC))
    assertEquals(emptyList<CallRingtone>(), rendered)
    ring.ring(CallRingtone.HEARTH)
    assertEquals(listOf(CallRingtone.HEARTH), rendered)
  }

  @Test fun preparingTheSameToneAgainCalculatesNothing() {
    repeat(3) { ring.prepare { CallRingtone.HEARTH } }
    work()
    assertEquals(listOf(CallRingtone.HEARTH), rendered)
    assertEquals(1, chimes)
  }

  /** Ring volume 0: the samples are asked for, but no track is made. */
  @Test fun theRingerPlaysThePreparedToneAndFollowsTheSetting() {
    var tone = CallRingtone.HEARTH
    val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    val prefs = Mockito.mock(SharedPreferences::class.java) { call ->
      when (call.method.name) {
        "getString" -> if (call.arguments[0] == "ringtone") tone.wire else call.arguments[1]
        "getInt" -> if (call.arguments[0] == "ringVolume") 0 else call.arguments[1]
        "getBoolean" -> call.arguments[1]
        "registerOnSharedPreferenceChangeListener" -> {
          listeners += call.arguments[0] as SharedPreferences.OnSharedPreferenceChangeListener
          null
        }
        else -> Mockito.RETURNS_DEFAULTS.answer(call)
      }
    }
    val context = Mockito.mock(Context::class.java)
    `when`(context.applicationContext).thenReturn(context)
    `when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(prefs)
    CallRinger.prepared = ring

    CallRinger.keepReady(context)
    work()
    CallRinger.ring(context)
    CallRinger.preview(context, CallRingtone.HEARTH)
    CallRinger.chime(context)
    assertEquals(listOf(CallRingtone.HEARTH), rendered)
    assertEquals(1, chimes)

    tone = CallRingtone.WIND // as another Portal's change arrives: through the same preferences
    listeners.single().onSharedPreferenceChanged(prefs, "ringtone")
    work()
    CallRinger.ring(context)
    assertEquals(listOf(CallRingtone.HEARTH, CallRingtone.WIND), rendered)
  }
}
