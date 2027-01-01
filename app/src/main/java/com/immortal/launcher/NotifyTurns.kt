/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log

/**
 * Whose turn it is on the message overlay. Nothing is drawn while a critical takeover is up: the message waits in
 * [NotifyWaiting], and what was on screen joins it. [NotificationOverlay] draws. Main thread only.
 */
internal class NotifyTurns(
    private val screen: Screen,
    private val now: () -> Long = MonotonicMs::now,
    private val criticalUp: () -> Boolean = { CriticalTakeover.up },
) : CriticalTakeover.Messages {
  interface Screen {
    /** The accessibility service is connected. */
    val ready: Boolean
    /** Draws [item] in place of what is there; false when no window could be added. */
    fun draw(item: NotifyWaiting.Item): Boolean
    fun clear()
    /** Runs [block] on the main thread, after what is happening now. */
    fun soon(block: () -> Unit)
  }

  /** What is on screen. */
  private var current: NotifyWaiting.Item? = null
  private var waiting = NotifyWaiting()
  private var criticalSince: Long? = null

  fun offer(item: NotifyWaiting.Item) {
    if (criticalUp()) {
      Log.i(TAG, "a critical alert is up; the message waits")
      return wait(item)
    }
    if (current?.keep == true) return wait(item)
    // One that waited and is only now on screen isn't lost to a newer message: it goes on after it. Nor is any to one of ours.
    current?.takeIf { it.late || item.keep }?.let(::wait)
    show(item)
  }

  /** The message on screen is done with, tapped or timed out: the next one shows. */
  fun ended() { leave(); next() }

  fun hostUp() = next()

  /** The accessibility service went, and its windows with it. */
  fun hostLost() {
    current?.takeIf { it.late }?.let(::wait)
    leave()
  }

  /** A critical takeover is about to be drawn: the message on screen waits until it is over. */
  override fun stepAside() {
    criticalSince = now()
    val showing = current ?: return
    leave()
    wait(showing)
  }

  /** The takeover is over: what waited shows, one message after another. */
  override fun stepBack() {
    criticalSince?.let { waiting = waiting.held(it, now()) }
    criticalSince = null
    if (waiting.items.isNotEmpty()) screen.soon(::next)
  }

  private fun next() {
    if (criticalUp() || !screen.ready || current != null) return
    val (item, rest, expired) = waiting.next(now())
    waiting = rest
    if (expired > 0) Log.w(TAG, "$expired messages waited too long; not shown")
    if (item != null) show(item)
  }

  private fun show(item: NotifyWaiting.Item) { current = item.takeIf(screen::draw) }

  private fun leave() { current = null; screen.clear() }

  private fun wait(item: NotifyWaiting.Item) {
    val (next, dropped) = waiting.add(item)
    waiting = next
    if (dropped > 0) Log.w(TAG, "too many messages waiting; dropped $dropped")
  }

  private companion object { const val TAG = "ImmortalNotifyOverlay" }
}
