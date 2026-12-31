/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The Timers card composed with its real rules and stand-ins for what it draws: double taps and holding a button. */
class TimerStartsTest {
  private val home = HomeComposition()
  private val pasta = TimerFavourite("Pasta", 10 * MINUTE, 2)
  private val begun = mutableListOf<Pair<String, Long>>()
  private val counted = mutableListOf<Pair<String, Long>>()
  private val acted = mutableListOf<Pair<SharedTimerAction, String>>()
  private val removed = mutableListOf<TimerFavourite>()
  private var slow: CompletableDeferred<Unit>? = null
  private var accepted = true

  private var first by mutableStateOf<SharedTimer?>(null)
  private var often by mutableStateOf(listOf(pasta))
  private lateinit var starts: TimerStarts
  private var hold: ((TimerFavourite) -> Unit)? = null
  private var act: ((SharedTimerAction) -> Unit)? = null
  private var question: Question? = null
  private var inFront by mutableStateOf(true)

  private class Question(val about: TimerFavourite, val yes: () -> Unit, val no: () -> Unit)

  private fun card(test: suspend (suspend () -> Unit) -> Unit) = home.run({
    starts = rememberTimerStarts(
        start = { name, ms ->
          begun += name to ms
          slow?.await()
          if (accepted) first = timer(name, ms)
          accepted
        },
        count = { name, ms -> counted += name to ms })
    CompositionLocalProvider(LocalApprovedLauncherPageActive provides inFront) { TimerCardPlace(first, often, starts, onAct = { action, id -> acted += action to id },
        remove = { gone -> removed += gone; often = often - gone },
        ask = { about, yes, no ->
          DisposableEffect(about) { question = Question(about, yes, no); onDispose { question = null } }
        },
        ready = { DisposableEffect(it) { hold = it; onDispose { hold = null } } },
        running = { _, onAct -> DisposableEffect(onAct) { act = onAct; onDispose { act = null } } }) }
  }, test)

  private fun timer(name: String, ms: Long) = SharedTimerOps.create("a1b2c3d4e5f6", name, "Kitchen", "self", ms, 0L, "self")!!

  @Test fun aDoubleTapStartsOneTimer() = card { settle ->
    settle()
    repeat(2) { starts.named("Pasta", 10 * MINUTE) }
    repeat(2) { starts.preset(5) }
    settle()
    home.elapsed = TimerStarts.HOLD_MS - 1
    starts.named("pasta ", 10 * MINUTE)
    starts.preset(5)
    settle()
    assertEquals(listOf("Pasta" to 10 * MINUTE, "5 min" to 5 * MINUTE), begun)
    home.elapsed = TimerStarts.HOLD_MS
    starts.preset(5)
    settle()
    assertEquals("wanted again later", 3, begun.size)
  }

  @Test fun anotherLengthOrNameStartsAtOnce() = card { settle ->
    settle()
    starts.preset(5)
    starts.preset(10)
    starts.named("Pasta", 10 * MINUTE)
    starts.named("Pasta", 12 * MINUTE)
    settle()
    assertEquals(4, begun.size)
  }

  @Test fun aSlowStartIsNotStartedAgain() = card { settle ->
    slow = CompletableDeferred()
    settle()
    starts.named("Pasta", 10 * MINUTE)
    settle()
    home.elapsed = 5 * TimerStarts.HOLD_MS
    starts.named("Pasta", 10 * MINUTE)
    settle()
    assertEquals(1, begun.size)
    slow!!.complete(Unit)
    settle()
    starts.named("Pasta", 10 * MINUTE)
    settle()
    assertEquals(2, begun.size)
  }

  @Test fun theSecondTapNeverPausesTheNewTimer() = card { settle ->
    settle()
    starts.named("Pasta", 10 * MINUTE)
    settle()
    assertNull("the starts are gone", hold)
    home.elapsed = TimerStarts.HOLD_MS - 1
    act!!(SharedTimerAction.PAUSE)
    act!!(SharedTimerAction.ADD)
    assertEquals(emptyList<Any>(), acted)
    home.elapsed = TimerStarts.HOLD_MS
    act!!(SharedTimerAction.PAUSE)
    assertEquals(listOf(SharedTimerAction.PAUSE to first!!.id), acted)
  }

  @Test fun onlyNamedStartsThatWorkedAreCounted() = card { settle ->
    settle()
    starts.preset(5)
    starts.named("Pasta", 10 * MINUTE)
    starts.named("Nothing", 0L)
    settle()
    accepted = false
    starts.named("Refused", 10 * MINUTE)
    settle()
    assertEquals(listOf("Pasta" to 10 * MINUTE), counted)
    assertEquals(3, begun.size)
  }

  @Test fun holdingAButtonAsksBeforeItIsRemoved() = card { settle ->
    settle()
    hold!!(pasta)
    settle()
    assertEquals(pasta, question?.about)
    question!!.no()
    settle()
    assertNull(question)
    assertEquals("Cancel keeps it", emptyList<TimerFavourite>(), removed)
    hold!!(pasta)
    settle()
    question!!.yes()
    settle()
    assertNull(question)
    assertEquals(listOf(pasta), removed)
    assertEquals("holding starts nothing", 0, begun.size)
  }

  @Test fun theQuestionGoesWithItsButton() = card { settle ->
    settle()
    hold!!(pasta)
    settle()
    assertNotNull(question)
    often = emptyList()
    settle()
    assertNull(question)
    often = listOf(pasta)
    settle()
    assertNull("not back with the button", question)
    hold!!(pasta)
    settle()
    assertNotNull("but asked again", question)
  }

  @Test fun theQuestionGoesForGoodWithThePage() = card { settle ->
    settle()
    hold!!(pasta)
    settle()
    inFront = false
    settle()
    assertNull(question)
    hold!!(pasta)
    settle()
    inFront = true
    settle()
    assertNull(question)
    assertEquals(emptyList<TimerFavourite>(), removed)
  }

  // --- the lines of the other timers ---

  @Composable
  private fun Line(timer: SharedTimer, now: () -> Long, drawn: (String) -> Unit) {
    val end = otherTimerEnd(timer, pausedTime = false, now)
    SideEffect { drawn(end) }
  }

  @Test fun aPausedLineSaysSoAndOnlyARunningOneTicks() {
    var now by mutableStateOf(0L)
    val running = timer("Pasta", 10 * MINUTE)
    val paused = SharedTimerOps.pause(running, MINUTE, "self")!!
    val ringing = SharedTimerOps.ring(running, 10 * MINUTE, "self")!!
    val drawn = mapOf(running to mutableListOf<String>(), paused to mutableListOf<String>(), ringing to mutableListOf<String>())
    home.run({ drawn.forEach { (timer, texts) -> Line(timer, { now }) { texts += it } } }) { settle ->
      settle()
      now = 1_000L
      settle()
    }
    assertEquals(listOf(10 * MINUTE, 10 * MINUTE - 1_000L).map(ApprovedToolsEverydayValidation::timerClock), drawn[running])
    assertEquals(listOf("Paused"), drawn[paused])
    assertEquals("Paused · 09:00", otherTimerEnd(paused, pausedTime = true) { error("a paused line never reads the clock") })
    assertEquals(listOf("Time’s up"), drawn[ringing])
  }

  private companion object {
    const val MINUTE = 60_000L
  }
}
