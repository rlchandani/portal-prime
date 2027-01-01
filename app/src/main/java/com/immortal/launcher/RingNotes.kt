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
 * Dismiss and Snooze: "Someone’s at the door". A note lives exactly as long as its card would have. Behind a call that
 * nobody here answered they stand on the call page ([CallNoteBar]) until it is over.
 */
internal object RingNotes {
  /** [onCall]: the line on the call page, which may stand there long: it says the time. [timerId]: one that Stop ends. */
  data class Note(val text: String, val untilMs: Long, val onCall: String = text, val timerId: String? = null)

  const val DOORBELL = "doorbell"
  const val DINNER = "dinner"
  /** The latest few, so they can never push the buttons off the screen. */
  const val MAX_SHOWN = 2

  private val state = MutableStateFlow<Map<String, Note>>(emptyMap())
  val notes: StateFlow<Map<String, Note>> = state.asStateFlow()

  fun timerKey(id: String) = "timer:$id"
  fun timerText(name: String) = if (name.isBlank() || name == SharedTimer.DEFAULT_NAME) "Timer done" else "Timer done: $name"

  /** A null or used-up [remainingMs] means the card is no longer relevant. */
  fun put(key: String, text: String, remainingMs: Long?, now: Long = MonotonicMs.now(), onCall: String = text, timerId: String? = null) =
      state.update {
        if (remainingMs == null || remainingMs <= 0L) it - key
        else (it - key) + (key to Note(text, now + remainingMs, onCall, timerId))
      }

  fun clear(key: String) = state.update { it - key }
  fun clearAll() { state.value = emptyMap() }

  /** The one line on the call page: a timer that rings, for it must be stopped, else the newest. Pure. */
  fun onCall(notes: Map<String, Note>, call: ActiveCall?): Note? = if (!ScreenOwner.takesScreen(call)) null
      else notes.values.lastOrNull { it.timerId != null } ?: notes.values.lastOrNull()

  /** Newest first. Pure. */
  fun shown(notes: Map<String, Note>, now: Long): List<String> =
      notes.values.filter { it.untilMs > now }.map { it.text }.reversed().take(MAX_SHOWN)
}
