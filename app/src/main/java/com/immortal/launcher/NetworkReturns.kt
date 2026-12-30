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

/** How often this Portal got a network since the app started: a reader that is waiting to try again need not wait longer. */
internal object NetworkReturns {
  private val state = MutableStateFlow(0)
  val count: StateFlow<Int> = state.asStateFlow()

  fun note() = state.update { it + 1 }
}
