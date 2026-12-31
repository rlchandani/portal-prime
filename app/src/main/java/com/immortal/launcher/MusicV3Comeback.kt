/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.net.ConnectivityManager
import com.immortal.launcher.youtube.YtLoaded
import com.immortal.launcher.youtube.YtResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.fold

/**
 * "Comes back as soon as it reconnects": what the music page could not read offline is read once more when the network is
 * back, never at intervals. `connected` is Android's own internet check ([HomeConnectivity.isConnected]).
 */
internal object MusicV3Comeback {
  /** [NetworkReturns] counts Wi-Fi and the internet behind it separately; when both come together they are one return. */
  const val SETTLE_MS = 1_000L

  /** There is a network, but YouTube isn't reached over it: no return may ever come, so this one has a button. */
  val UNREACHABLE = MusicV3Message("YouTube can't be reached right now", "Try again in a minute.")

  private val NO_TAPS = MutableStateFlow(0)

  /** Whether this Portal has any network at all, with or without internet behind it. */
  suspend fun hasNetwork(context: Context): Boolean = HomeConnectivity.isConnected(context, probe = {
    (it.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork != null
  })

  /** What to say when YouTube was not reached: [offline] is true only without a [network]. */
  fun notReached(network: Boolean, offline: MusicV3Message): MusicV3Message = if (network) UNREACHABLE else offline

  /**
   * Until [returns] is past [seen] and the internet answers, or until a tap counts [again] on (then true). Wi-Fi alone is
   * no return, as a try then would be wasted; [still] hears of it.
   */
  suspend fun awaitReturn(
      returns: StateFlow<Int>,
      seen: Int,
      connected: suspend () -> Boolean,
      wait: suspend (Long) -> Unit,
      again: StateFlow<Int> = NO_TAPS,
      still: suspend () -> Unit = {},
  ): Boolean {
    val taps = again.value
    var last = seen
    while (true) {
      combine(returns, again) { count, tap -> count to tap }.first { (count, tap) -> count != last || tap != taps }
      if (again.value != taps) return true
      wait(SETTLE_MS)
      // Before the check: an internet that comes right after it counts on and is looked at again.
      last = returns.value
      if (connected()) return false
      still()
    }
  }

  /**
   * Reads one library list with [flow] and hands every state to [show]. Ends once a list shows, however old: that one is
   * never read again. Not reached waits for the network or a tap on Try again ([again]), "didn't answer" for the tap.
   */
  suspend fun <T> keepLibrary(
      returns: StateFlow<Int>,
      connected: suspend () -> Boolean,
      network: suspend () -> Boolean,
      again: StateFlow<Int>,
      wait: suspend (Long) -> Unit = { delay(it) },
      flow: () -> Flow<YtResult<YtLoaded<T>>>,
      show: (MusicV3Load<T>) -> Unit,
  ) {
    val sayNotReached: suspend () -> Unit = { show(MusicV3Load.Problem(notReached(network(), MusicV3Load.OFFLINE))) }
    show(MusicV3Load.Loading)
    while (true) {
      val seen = returns.value
      val end = flow().fold<YtResult<YtLoaded<T>>, YtResult<YtLoaded<T>>?>(null) { shown, answer ->
        val next = MusicV3LoadMerge.next(shown, answer)
        if (next == YtResult.Offline) sayNotReached() else show(MusicV3Load.from(next))
        next
      }
      when (end) {
        YtResult.Offline -> if (awaitReturn(returns, seen, connected, wait, again, still = sayNotReached)) show(MusicV3Load.Loading)
        is YtResult.Failed -> {
          val taps = again.value
          again.first { it != taps }
          show(MusicV3Load.Loading)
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
