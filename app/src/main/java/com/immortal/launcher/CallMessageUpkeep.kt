/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Disk work that comes back every few hours, on [CoroutineScope]'s own threads: never the main one. */
internal object CallMessageUpkeep {
  /** The first time after [everyMs]. One round at a time, and one that fails stops neither the others nor the next round. */
  fun start(scope: CoroutineScope, everyMs: Long, failed: (Exception) -> Unit, vararg work: () -> Unit): Job = scope.launch {
    while (isActive) {
      delay(everyMs)
      for (one in work) {
        try {
          one()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          failed(e)
        }
      }
    }
  }
}
