/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** Main-thread ownership policy; remote polling extends one lease, never adds listeners. */
internal class MusicSessionLease(private val remoteLifetimeMs: Long) {
  private var remoteUntilMs = 0L

  init { require(remoteLifetimeMs > 0) }

  fun touchRemote(nowMs: Long) {
    remoteUntilMs = maxOf(remoteUntilMs, nowMs + remoteLifetimeMs)
  }
  fun shouldObserve(nowMs: Long) = nowMs < remoteUntilMs
  fun idleDelayMs(nowMs: Long): Long = (remoteUntilMs - nowMs).coerceAtLeast(0)
}
