/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.immortal.launcher.ui.components.OnResumeAfterFirstComposition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings › People › Privacy & Camera: the room picture. Not a registered setting and not in the search list, so
 * nothing outside this page can turn it on or start the picture screen.
 */
@Composable
internal fun RoomLookSettingsBlock() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val allowed by RoomLookPortal.allowed.collectAsState()
  var changes by remember { mutableIntStateOf(0) }
  val setup by produceState<RoomLookSetup?>(null, changes, allowed) { value = withContext(Dispatchers.IO) { RoomLookPortal.setup(context) } }
  var pairing by remember { mutableStateOf(false) }
  var choosing by remember { mutableStateOf(false) }
  var problem by remember { mutableStateOf<String?>(null) }
  val tap = remember { RoomLookTap() }
  OnResumeAfterFirstComposition { // back from the picture screen, or from a changed Home Assistant
    tap.over()
    changes++
  }
  SectionLabel(RoomLookCopy.SECTION)
  Card {
    CompositionLocalProvider(LocalApprovedSettingsHelp provides RoomLookCopy.HELP) {
      ToggleRow(RoomLookCopy.SWITCH, allowed, enabled = setup?.paired == true || allowed, feature = FeatureRegistry.ROOM_PICTURE) { on ->
        problem = null
        if (on) choosing = true else RoomLookPortal.stop()
      }
    }
    Divider()
    NavRow(RoomLookCopy.TRY, subLabel = RoomLookCopy.TRY_HELP) {
      if (tap.starts(SystemClock.elapsedRealtime())) {
        val person = RoomLookPortal.person(held = false)
        scope.launch {
          val why = tryHere(context, person)
          problem = why?.let(RoomLookCopy::refusal)
          if (why != null) tap.over()
        }
      }
    }
    if (setup?.paired == false) {
      Divider()
      NavRow(RoomLookCopy.CONNECT, subLabel = RoomLookCopy.CONNECT_HELP) {
        val here = RoomLookPortal.person(held = false).here
        problem = if (here) null else RoomLookCopy.refusal(RoomLookRefusal.NEEDS_PERSON)
        pairing = here
      }
    }
    if (setup?.kept == true) {
      Divider()
      RoomLookForgetRow { result ->
        problem = result
        changes++
      }
    }
  }
  val state = problem ?: rememberRoomLookLine() ?: setup?.let(RoomLookCopy::standing)
  if (state != null) FooterNote(state)
  if (pairing) RoomLookPairDialog(onDismiss = { pairing = false }) {
    pairing = false
    changes++
  }
  if (choosing) RoomLookAllowDialog(onDismiss = { choosing = false }) { time ->
    val person = RoomLookPortal.person(held = true)
    choosing = false
    scope.launch {
      problem = withContext(Dispatchers.Default) { RoomLookPortal.allow(context, time, person) }?.let(RoomLookCopy::refusal)
      changes++ // a changed Home Assistant was just found out: offer to connect again
    }
  }
}

/** Main thread, except for the checks. */
private suspend fun tryHere(context: Context, person: RoomLookPerson): RoomLookRefusal? {
  val why = withContext(Dispatchers.Default) { RoomLookPortal.tryHere(context, person) }
  if (why == null) {
    try {
      context.startActivity(Intent(context, RoomLookActivity::class.java))
    } catch (e: RuntimeException) {
      Log.w("HearthpaneRoomLook", "picture screen not started: ${e.javaClass.simpleName}")
      RoomLookPass.shared.drop()
      return RoomLookRefusal.NOT_IN_FRONT
    }
  }
  return why
}

/** For how long, then the press-and-hold at this Portal. */
@Composable
private fun RoomLookAllowDialog(onDismiss: () -> Unit, onHeld: (RoomLookTime) -> Unit) {
  var time by remember { mutableStateOf(RoomLookTime.ONE_HOUR) }
  ApprovedSettingsDialog(RoomLookCopy.HOLD_TITLE, onDismiss, help = "${RoomLookCopy.HELP} ${RoomLookCopy.HOLD_HELP}") {
    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      Card {
        RoomLookTime.entries.forEachIndexed { i, t ->
          if (i > 0) Divider()
          NavRow(RoomLookCopy.time(t), value = if (t == time) "Chosen" else "") { time = t }
        }
      }
      HoldToConfirm(Modifier.fillMaxWidth()) { onHeld(time) }
      ApprovedSettingsTextButton(RoomLookCopy.NOT_NOW, onDismiss)
    }
  }
}
