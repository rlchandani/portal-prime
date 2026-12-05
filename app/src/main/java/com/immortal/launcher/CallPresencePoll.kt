/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** How often an on-screen Calls surface asks the rooms who's around (presence goes stale after 90 s). */
internal const val CALL_PRESENCE_POLL_MS = 30_000L

/**
 * Asks the house for fresh presence while this screen is started, and stops while it's hidden: a plain
 * `LaunchedEffect` loop kept sending hellos from a backgrounded Calls app (found 2026-12-04).
 */
@Composable
internal fun RefreshCallPresenceWhileStarted(pollMs: Long = CALL_PRESENCE_POLL_MS) {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  LaunchedEffect(owner) {
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) { Calling.refreshPresence(context); delay(pollMs) }
    }
  }
}
