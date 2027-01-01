/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.IntercomAskBook.Status
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * How a request or a listening session ends on the asking Portal. The row always gives the reason unless a person here
 * tapped Stop. [ping] sounds only when a room that was heard falls silent and nobody here did anything: whoever left the
 * page knows it, and a call or an alarm that took the page makes its own sound. Main thread.
 */
internal class IntercomAskEnding(private val asking: MutableStateFlow<Status>, private val loss: IntercomLoss? = null,
    private val ping: (Context) -> Unit) {
  fun byHand() { asking.value = Status.Idle; loss?.over() }

  fun byLeaving() { asking.value = IntercomAskBook.left(asking.value); loss?.over() }

  /** By the other room, the network or the time limit. */
  fun byItself(app: Context, why: String) {
    val before = asking.value
    val peer = IntercomAskBook.peer(before) ?: return
    asking.value = Status.Ended(peer, why)
    loss?.over()
    if (before is Status.Listening) ping(app)
  }
}

/**
 * The system's own photo frame (a dream) lies over Home without Home noticing: the page stays resumed and only stops
 * drawing, so nothing that watches the page would run. While something is listened to the screen doesn't time out, so a
 * person started this frame: the pages in front are told, and end what runs as if they were left. Main thread.
 */
internal object IntercomFrame {
  private val pages = LinkedHashMap<Any, () -> Unit>()

  fun watch(page: Any, covered: () -> Unit) { pages[page] = covered }
  fun unwatch(page: Any) { pages -= page }
  fun came() = pages.values.toList().forEach { it() }
}

/**
 * Counts the Intercom pages in front. When the last one goes, in whatever way (another tool, tab, screen or app), what it
 * started is ended, or the other room's microphone would stay open. Turning the Portal builds the page anew: then it has
 * [TURN_MS] to come back. Main thread.
 */
internal class IntercomPages(private val later: (Long, () -> Unit) -> Unit) {
  private var inFront = 0

  fun shown() { inFront++ }

  /** [turning]: the screen is only being built anew. */
  fun gone(turning: Boolean, leave: () -> Unit) {
    inFront--
    later(if (turning) TURN_MS else 0L) { if (inFront == 0) leave() }
  }

  companion object {
    const val TURN_MS = 5_000L
  }
}
