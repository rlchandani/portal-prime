/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * One line each for the cards waiting behind a ringing alarm ([ScreenOwner.cardsWait]), shown on the ring screen above
 * Dismiss and Snooze: "Someone’s at the door". A note lives exactly as long as its card would have.
 */
internal object RingNotes {
  data class Note(val text: String, val untilMs: Long)

  const val DOORBELL = "doorbell"
  const val DINNER = "dinner"
  /** The latest few, so they can never push the buttons off the screen. */
  const val MAX_SHOWN = 2

  private val state = MutableStateFlow<Map<String, Note>>(emptyMap())
  val notes: StateFlow<Map<String, Note>> = state.asStateFlow()

  fun timerKey(id: String) = "timer:$id"
  fun timerText(name: String) = if (name.isBlank() || name == SharedTimer.DEFAULT_NAME) "Timer done" else "Timer done: $name"

  /** A null or used-up [remainingMs] means the card is no longer relevant. */
  fun put(key: String, text: String, remainingMs: Long?, now: Long = MonotonicMs.now()) = state.update {
    if (remainingMs == null || remainingMs <= 0L) it - key else (it - key) + (key to Note(text, now + remainingMs))
  }

  fun clear(key: String) = state.update { it - key }
  fun clearAll() { state.value = emptyMap() }

  /** Newest first. Pure. */
  fun shown(notes: Map<String, Note>, now: Long): List<String> =
      notes.values.filter { it.untilMs > now }.map { it.text }.reversed().take(MAX_SHOWN)
}
