/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Whether Call everyone can send, followed while its sheet is open. [ask] says whether this Portal is
 * online (house Wi-Fi is enough, internet isn't needed); [greet] says hello to the other rooms, on
 * opening and each time the network is back, so that their names appear. Both run on [io].
 */
internal class DinnerOnline(
    private val ask: suspend () -> Boolean,
    private val greet: suspend () -> Unit,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val io: CoroutineContext = Dispatchers.IO,
) {
  private val mutableOffline = MutableStateFlow(false)

  /** False until the first answer, so that opening the sheet never flashes the offline line. */
  val offline: StateFlow<Boolean> = mutableOffline.asStateFlow()

  /** Kept across a pause of [watch]: coming back to an open sheet is no return of the network. */
  private var wasOnline = false

  /** Asks again every [EVERY_MS] until cancelled. */
  suspend fun watch() {
    withContext(io) {
      while (true) {
        val online = ask()
        val returned = online && !wasOnline
        wasOnline = online
        mutableOffline.value = !online
        if (returned) greet()
        wait(EVERY_MS)
      }
    }
  }

  companion object {
    const val EVERY_MS = 3_000L
  }
}
