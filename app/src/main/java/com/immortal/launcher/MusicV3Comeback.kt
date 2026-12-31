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
   * old: that one is never read again. Offline waits for the network, "didn't answer" for a tap on Try again ([again]).
   */
  suspend fun <T> keepLibrary(
      returns: StateFlow<Int>,
      connected: suspend () -> Boolean,
      again: StateFlow<Int>,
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
      when (end) {
        YtResult.Offline -> awaitReturn(returns, seen, connected, wait)
        is YtResult.Failed -> {
          val taps = again.value
          again.first { it != taps }
          show(null)
        }
        else -> return
      }
    }
  }

  /**
   * The Search tab's part: hands the last search to [run] once per return, if it is still offline and nothing else was
   * typed. A search that is out is waited for: it may have begun before the return.
   */
  suspend fun repeatSearch(
      states: Flow<MusicV3SearchState>,
      sent: MusicV3SearchSent,
      returns: StateFlow<Int>,
      connected: suspend () -> Boolean,
      wait: suspend (Long) -> Unit = { delay(it) },
      run: (String) -> Unit,
  ) {
    while (true) {
      awaitReturn(returns, sent.at, connected, wait)
      val state = states.first { it.outcome !is MusicV3SearchOutcome.Searching }
      if (sent.at == returns.value) continue
      sent.at = returns.value
      repeatable(state)?.let(run)
    }
  }

  /** The search [state] promised to bring back; null when there is none or today's budget doesn't allow it. */
  private fun repeatable(state: MusicV3SearchState): String? = state.submitted?.takeIf {
    state.outcome == MusicV3SearchOutcome.Offline && state.query.trim() == it && MusicV3Rules.canSubmit(it, state.remaining, state.recent)
  }
}

/** [NetworkReturns.count] when the last search was sent or its return was dealt with. Main thread only. */
internal class MusicV3SearchSent {
  var at = 0

  companion object {
    /** Outlives the tab, as the shown state does: coming back to Search is no new return. */
    val shared = MusicV3SearchSent()
  }
}
