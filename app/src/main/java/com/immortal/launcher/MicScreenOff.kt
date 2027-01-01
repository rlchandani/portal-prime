/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * Tells a page that holds the microphone that the screen went off. The page stopping isn't enough: a doorbell, a timer or
 * an announcement can light the screen again before Android stops the page, and then it never does. Main thread only.
 */
internal class MicScreenOff(private val context: Context, private val end: () -> Unit) {
  private var watching = false
  private val receiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (watching && CallScreenOff.endsMicrophone(intent.action)) end()
    }
  }

  fun start() {
    if (watching) return
    context.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
    watching = true
  }

  fun stop() {
    if (!watching) return
    watching = false
    context.unregisterReceiver(receiver)
  }
}

/**
 * While the microphone is [inUse], [onEnd] runs when the screen goes off and when the page is no longer on screen. Both can
 * happen for the same press of the power key, so [onEnd] must bear being called twice.
 */
@Composable
internal fun MicEndsUnseen(inUse: Boolean, onEnd: () -> Unit) {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  val end by rememberUpdatedState(onEnd)
  DisposableEffect(context, owner, inUse) {
    if (!inUse) return@DisposableEffect onDispose { }
    val screen = MicScreenOff(context) { end() }
    val page = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) end() }
    screen.start()
    owner.lifecycle.addObserver(page)
    if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) end()
    onDispose {
      screen.stop()
      owner.lifecycle.removeObserver(page)
    }
  }
}
