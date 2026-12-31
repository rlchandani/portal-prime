/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.youtube.YtLoaded
import com.immortal.launcher.youtube.YtResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.fold

/**
 * "Comes back as soon as it reconnects": what the music page could not read offline is read once more when the network is
 * back, never at intervals. `connected` is Android's own internet check ([HomeConnectivity.isConnected]).
 */
internal object MusicV3Comeback {
  /** [NetworkReturns] counts Wi-Fi and the internet behind it separately; when both come together they are one return. */
  const val SETTLE_MS = 1_000L

  /** Until [returns] is past [seen] and the internet answers. Wi-Fi alone is no return: a try then would be wasted. */
  suspend fun awaitReturn(returns: StateFlow<Int>, seen: Int, connected: suspend () -> Boolean, wait: suspend (Long) -> Unit) {
    var last = seen
    while (true) {
      returns.first { it != last }
      wait(SETTLE_MS)
      // Before the check: an internet that comes right after it counts on and is looked at again.
      last = returns.value
      if (connected()) return
    }
  }

  /**
   * Reads one library list with [flow] and hands every state to [show] (null = loading). Ends once a list shows, however
   * old: that one is never read again. Offline waits for the network.
   */
  suspend fun <T> keepLibrary(
      returns: StateFlow<Int>,
      connected: suspend () -> Boolean,
      wait: suspend (Long) -> Unit = { delay(it) },
      flow: () -> Flow<YtResult<YtLoaded<T>>>,
      show: (YtResult<YtLoaded<T>>?) -> Unit,
  ) {
    show(null)
    while (true) {
      val seen = returns.value
      val end = flow().fold<YtResult<YtLoaded<T>>, YtResult<YtLoaded<T>>?>(null) { shown, answer ->
        MusicV3LoadMerge.next(shown, answer).also { show(it) }
      }
      if (end != YtResult.Offline) return
      awaitReturn(returns, seen, connected, wait)
    }
  }
}
