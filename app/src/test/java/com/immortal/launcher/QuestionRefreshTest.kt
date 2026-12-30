/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the Question card on Home changes: on a tap, at midnight and on return. */
class QuestionRefreshTest {
  private class Owner : LifecycleOwner {
    val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    override val lifecycle: Lifecycle get() = registry
  }

  private val owner = Owner()
  private var now = at(15, 23, 59)
  private var tick by mutableStateOf(WallClockDay.of(now))
  private lateinit var shown: DailyQuestion

  private fun at(day: Int, hour: Int, minute: Int): Long =
      LocalDateTime.of(2026, 6, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
  private fun questionOf(day: Int) = DailyContent.triviaOn(LocalDate.of(2026, 6, day).toEpochDay())
  private fun assertShown(day: Int, open: Boolean) = assertEquals(questionOf(day) to open, shown.trivia to shown.open)

  private fun card(test: suspend (suspend () -> Unit) -> Unit) = HomeComposition().run({
    CompositionLocalProvider(LocalLifecycleOwner provides owner) { shown = rememberDailyQuestion(tick, nowMs = { now }) }
  }, test)

  @Test fun aTapShowsTheAnswerAndTheNextHidesIt() = card { settle ->
    settle()
    assertShown(15, open = false)
    shown.tap()
    settle()
    assertShown(15, open = true)
    shown.tap()
    settle()
    assertShown(15, open = false)
  }

  @Test fun midnightAsksTheNextQuestionWithItsAnswerHidden() = card { settle ->
    settle()
    shown.tap()
    settle()
    now = at(16, 0, 0)
    tick = WallClockDay.of(now)
    settle()
    assertShown(16, open = false)
    shown.tap()
    settle()
    assertShown(16, open = true)
  }

  @Test fun aReturnAfterMidnightDoesNotWaitForTheNextTick() = card { settle ->
    settle()
    shown.tap()
    settle()
    owner.registry.currentState = Lifecycle.State.CREATED
    now = at(16, 7, 0)
    settle()
    assertShown(15, open = true)
    owner.registry.currentState = Lifecycle.State.RESUMED
    settle()
    assertShown(16, open = false)
  }

  @Test fun aReturnOnTheSameDayKeepsTheAnswerOpen() = card { settle ->
    settle()
    shown.tap()
    settle()
    owner.registry.currentState = Lifecycle.State.CREATED
    owner.registry.currentState = Lifecycle.State.RESUMED
    settle()
    assertShown(15, open = true)
  }
}
