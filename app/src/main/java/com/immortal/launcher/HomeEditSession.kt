/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * When Customize ends by itself. Screen off and the system screensaver already ended it, but the photo frame opened as
 * an Activity ([IdleFrameTimer], a phone, Home Assistant) announces neither, and a screen kept on (music playing, no
 * screen timeout) never ends at all: whoever tapped Home next was still in Customize.
 */
internal object HomeEditSession {
  /** Customize closes after this long without a touch. */
  const val IDLE_MS = 5 * 60_000L
  /** How often Home is looked at, so time in another screen counts as use. */
  const val STEP_MS = 30_000L

  private val touchedAt = AtomicLong()
  private val frames = MutableStateFlow(0)
  /** Counts the times the photo frame came up. */
  val framesShown: StateFlow<Int> = frames.asStateFlow()

  /** A touch or key on Home or in one of its dialogs ([ReportHomeDialogTouches]), or Customize opening. */
  fun touched(nowMs: Long) = touchedAt.set(nowMs)

  fun frameShown() = frames.update { it + 1 }

  /**
   * How long to wait before asking again, or null once Customize should close. While another screen is in front, such
   * as an app widget's setup, its touches can't be seen, so that time counts as use: the widget being set up is kept.
   */
  fun nextCheckMs(nowMs: Long, homeInFront: Boolean): Long? {
    if (!homeInFront) touched(nowMs)
    val left = IDLE_MS - (nowMs - touchedAt.get())
    return if (left <= 0) null else minOf(left, STEP_MS)
  }
}
