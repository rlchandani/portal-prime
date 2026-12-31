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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** "Unlock Front door?" with Cancel and Unlock, over the whole page. Drawn only while the question is open. */
@Composable
internal fun HaQuestionCard(q: HaDashboardGuard.Question, onShown: (HaDashboardGuard.Question) -> Unit, onCancel: () -> Unit,
    onConfirm: (HaDashboardGuard.Question) -> Unit) {
  val d = LocalHaDims.current
  val c = LocalHaColors.current
  BackHandler(onBack = onCancel)
  Box(Modifier.fillMaxSize().drawBehind { onShown(q) }.background((if (c.dark) CcDark else CcLight).scrim).dismissScrim("Cancel", onCancel)
      .padding(d.pad.dp), contentAlignment = Alignment.Center) {
    Column(Modifier.widthIn(max = CARD_WIDTH.dp).fillMaxWidth().haCard(c, HaShape.Tile).blockScrimTaps()
        .semantics { paneTitle = q.title }.verticalScroll(rememberScrollState()).padding(d.pad.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
      HaText(q.title, d.empty, c.text, serif = true, lines = 4, lineHeight = 1.1f)
      HaText(q.text, d.body, c.sec, lines = 6, lineHeight = 1.4f)
      Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End)) {
        HaPill("Cancel", onCancel)
        HaPill(q.confirm, { onConfirm(q) }, primary = true)
      }
    }
  }
}

/** Calls [dismiss] when the screen turns, the page is left, or the screensaver or the night takes the screen. */
@Composable
internal fun HaQuestionLeaves(dismiss: () -> Unit) {
  val latest by rememberUpdatedState(dismiss)
  val orientation = LocalConfiguration.current.orientation
  LaunchedEffect(orientation) { latest() }
  val owner = LocalLifecycleOwner.current
  DisposableEffect(owner) {
    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) latest() }
    owner.lifecycle.addObserver(observer)
    onDispose { owner.lifecycle.removeObserver(observer) }
  }
  // A screensaver doesn't always pause the page under it.
  val context = LocalContext.current
  DisposableEffect(context) {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(c: Context, intent: Intent) { latest() }
    }
    ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
      addAction(Intent.ACTION_SCREEN_OFF)
      addAction(Intent.ACTION_DREAMING_STARTED)
    }, ContextCompat.RECEIVER_NOT_EXPORTED)
    onDispose { runCatching { context.unregisterReceiver(receiver) } }
  }
}

private const val CARD_WIDTH = 720
