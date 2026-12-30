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

/** What Android made of an alarm it was asked for: [MAYBE_LATE] without its leave for exact times, [REFUSED] not at all. */
internal enum class AlarmArmed { ON_TIME, MAYBE_LATE, REFUSED }

/**
 * Alarms that are on but that Android didn't take as asked, by id, for the screens that show alarms. Kept in memory
 * only: every app start and boot arms them all again and finds out anew.
 */
internal object AlarmRefusals {
  private val state = MutableStateFlow<Map<Int, AlarmArmed>>(emptyMap())
  val all: StateFlow<Map<Int, AlarmArmed>> = state.asStateFlow()

  /** [armed] is null when [id] is not to ring any more. */
  fun record(id: Int, armed: AlarmArmed?) = state.update {
    if (armed == null || armed == AlarmArmed.ON_TIME) it - id else it + (id to armed)
  }

  /** Android refused [id] altogether: no screen or voice may say when it rings. */
  fun refused(id: Int): Boolean = state.value[id] == AlarmArmed.REFUSED

  internal fun clearForTest() { state.value = emptyMap() }
}
