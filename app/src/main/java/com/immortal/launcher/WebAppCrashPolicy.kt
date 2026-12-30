/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * What happens after a web page's render process died. Nothing reloads by itself: a page that dies at once would go
 * round and round, so each new view takes a person's request. Main thread only.
 */
internal class WebAppCrashPolicy {
  private var stopped = false
  private var asked = false

  /** The dead view was the [current] one, or an old one. True: say that the page stopped. */
  fun viewGone(current: Boolean, closing: Boolean): Boolean {
    if (!current || closing) return false
    stopped = true
    asked = false
    return true
  }

  /** Somebody wants the stopped page again, or another one in its place. False: no page is stopped, or they asked already. */
  fun askAgain(): Boolean {
    if (!stopped || asked) return false
    asked = true
    return true
  }

  /** What opening an address does to this screen, which may already show one. */
  enum class Opening { NOTHING, LOAD, NEW_VIEW }

  /** The page is opened again from outside, at an [otherAddress] or the same. A stopped page needs a new view for either. */
  fun opened(otherAddress: Boolean): Opening = when {
    askAgain() -> Opening.NEW_VIEW
    otherAddress -> Opening.LOAD
    else -> Opening.NOTHING
  }

  /** Whether a new view may be made now: once for each request, and only on the screen. */
  fun tryRestart(foreground: Boolean): Boolean {
    if (!asked || !foreground) return false
    stopped = false
    asked = false
    return true
  }
}
