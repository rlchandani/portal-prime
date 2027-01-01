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
 * an announcement can light the screen again before Android stops the page, and then it never does. It listens as long as the
 * page is there and asks [inUse] when the message comes, so that a microphone opened a moment ago counts. Main thread only.
 */
internal class MicScreenOff(private val context: Context, private val inUse: () -> Boolean, private val end: () -> Unit) {
  private var watching = false
  private val receiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (watching && CallScreenOff.endsMicrophone(intent.action)) left()
    }
  }

  /** The screen went off, or the page is no longer on it. */
  fun left() { if (inUse()) end() }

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
 * If the microphone is [inUse] when the screen goes off or the page is no longer on screen, [onEnd] runs. [inUse] has to read
 * the page's state itself: a value from the last composition doesn't know of a tap in this frame.
 */
@Composable
internal fun MicEndsUnseen(inUse: () -> Boolean, onEnd: () -> Unit) {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  val used by rememberUpdatedState(inUse)
  val end by rememberUpdatedState(onEnd)
  DisposableEffect(context, owner) {
    val screen = MicScreenOff(context, { used() }) { end() }
    val page = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) screen.left() }
    screen.start()
    owner.lifecycle.addObserver(page)
    onDispose {
      screen.stop()
      owner.lifecycle.removeObserver(page)
    }
  }
}
