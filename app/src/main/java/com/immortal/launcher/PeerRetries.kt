/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Exchanges that failed, one per Portal: three more tries soon, then one with each [beat] for a day. After that the
 * Portal is taken to be off; it announces itself when it starts.
 */
internal class PeerRetries(
    private val later: (Long, Runnable) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val attempt: (HouseholdListPeerAuth.Signal) -> Unit,
) {
  /** [timer] is null once the quick tries are used up. */
  private class Open(val signal: HouseholdListPeerAuth.Signal, val failures: Int, val beats: Int, val timer: Runnable?)

  private val open = LinkedHashMap<String, Open>()

  /** The Portal behind [signal] said something new, or the exchange with it worked. */
  @Synchronized fun clear(signal: HouseholdListPeerAuth.Signal) {
    open.remove(key(signal))?.timer?.let(cancel)
  }

  @Synchronized fun failed(signal: HouseholdListPeerAuth.Signal) {
    val before = open[key(signal)]
    before?.timer?.let(cancel)
    val failures = before?.failures ?: 0
    val timer = RETRY_MS.getOrNull(failures)?.let { delayMs -> Runnable { attempt(signal) }.also { later(delayMs, it) } }
    open[key(signal)] = Open(signal, failures + 1, before?.beats ?: 0, timer)
  }

  fun beat() = due().forEach(attempt)

  @Synchronized private fun due(): List<HouseholdListPeerAuth.Signal> {
    val waiting = open.filterValues { it.timer == null }
    waiting.forEach { (key, o) ->
      if (o.beats >= MAX_BEATS) open.remove(key) else open[key] = Open(o.signal, o.failures, o.beats + 1, timer = null)
    }
    return waiting.values.filter { it.beats < MAX_BEATS }.map { it.signal }
  }

  private fun key(signal: HouseholdListPeerAuth.Signal): String = "${signal.host}:${signal.port}"

  companion object {
    val RETRY_MS = listOf(5_000L, 30_000L, 120_000L)
    /** About a day of [HouseholdBeat]s. */
    const val MAX_BEATS = 96
  }
}
