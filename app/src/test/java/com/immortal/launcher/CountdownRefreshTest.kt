/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito

/** When the Countdown card on Home changes its words: at midnight, on return and after a save. */
class CountdownRefreshTest {
  private class Owner : LifecycleOwner {
    val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    override val lifecycle: Lifecycle get() = registry
  }

  private val owner = Owner()
  private val prefs = Mockito.mock(SharedPreferences::class.java)
  private val context = Mockito.mock(Context::class.java).also {
    Mockito.`when`(it.getSharedPreferences("immortal_countdown", Context.MODE_PRIVATE)).thenReturn(prefs)
  }
  private var now = at(15, 23, 59)
  private var tick by mutableStateOf(WallClockDay.of(now))
  private var saved = listOf(event("Birthday", 16))
  private var reads = 0
  private var shown: List<CountdownCardLine>? = emptyList()

  private fun at(day: Int, hour: Int, minute: Int): Long =
      LocalDateTime.of(2026, 6, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
  private fun event(label: String, day: Int) = CountdownConfig.Event(day.toLong(), label, "", 6, day, 0)
  private fun said() = shown?.map { "${it.name} ${it.phrase}" }

  private fun card(answer: CompletableDeferred<Unit> = CompletableDeferred(Unit), test: suspend (suspend () -> Unit) -> Unit) =
      HomeComposition().run({
        CompositionLocalProvider(LocalLifecycleOwner provides owner) {
          shown = rememberCountdowns(context, tick, nowMs = { now }, load = { reads++; answer.await(); saved })?.lines
        }
      }, test)

  @Test fun atMidnightTomorrowBecomesTodayWithoutReadingAgain() = card { settle ->
    settle()
    assertEquals(listOf("Birthday tomorrow"), said())
    val before = reads
    now = at(16, 0, 0)
    tick = WallClockDay.of(now)
    settle()
    assertEquals(listOf("Birthday today"), said())
    assertEquals(before, reads)
  }

  @Test fun aReturnAfterMidnightDoesNotWaitForTheNextTick() = card { settle ->
    settle()
    owner.registry.currentState = Lifecycle.State.CREATED
    now = at(16, 7, 0)
    settle()
    assertEquals(listOf("Birthday tomorrow"), said())
    owner.registry.currentState = Lifecycle.State.RESUMED
    settle()
    assertEquals(listOf("Birthday today"), said())
  }

  @Test fun aSaveShowsAtOnce() {
    var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    Mockito.doAnswer { call -> listener = call.getArgument(0); null }.`when`(prefs)
        .registerOnSharedPreferenceChangeListener(Mockito.any(SharedPreferences.OnSharedPreferenceChangeListener::class.java))
    card { settle ->
      settle()
      saved = saved + event("Trip", 17)
      listener!!.onSharedPreferenceChanged(prefs, "events")
      settle()
      assertEquals(listOf("Birthday tomorrow", "Trip in 2 days"), said())
      saved = emptyList()
      listener!!.onSharedPreferenceChanged(prefs, "events")
      settle()
      assertEquals(emptyList<String>(), said())
    }
  }

  /** Off, the card says what it always said; the switch changes only the words, at once and both ways. */
  @Test fun theSleepsSwitchChangesTheOpenCardAndOffLeavesTheUsualWords() {
    val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    Mockito.doAnswer { call -> listeners.add(call.getArgument(0)); null }.`when`(prefs)
        .registerOnSharedPreferenceChangeListener(Mockito.any(SharedPreferences.OnSharedPreferenceChangeListener::class.java))
    fun switch(on: Boolean) {
      Mockito.`when`(prefs.getBoolean("sleeps", false)).thenReturn(on)
      listeners.toList().forEach { it.onSharedPreferenceChanged(prefs, "sleeps") }
    }
    saved = listOf(event("Party", 15), event("Birthday", 16), event("Trip", 20))
    val usual = listOf("Party today", "Birthday tomorrow", "Trip in 5 days")
    card { settle ->
      settle()
      assertEquals(usual, said())
      switch(true)
      settle()
      assertEquals(listOf("Party Today", "Birthday 1 sleep", "Trip 5 sleeps"), said())
      now = at(16, 0, 0)
      tick = WallClockDay.of(now)
      settle()
      assertEquals(listOf("Birthday Today", "Trip 4 sleeps", "Party in 364 days"), said())
      now = at(15, 23, 59)
      tick = WallClockDay.of(now)
      switch(false)
      settle()
      assertEquals(usual, said())
    }
  }

  @Test fun anUnreadListIsNotAnEmptyOne() {
    val answer = CompletableDeferred<Unit>()
    card(answer) { settle ->
      settle()
      assertNull(shown)
      answer.complete(Unit)
      settle()
      assertEquals(listOf("Birthday tomorrow"), said())
    }
  }
}
