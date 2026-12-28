/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val QR_PX = 480
private const val QR_MARGIN = 2
private val QR_SIZE = 320.dp

/**
 * Connects one Home Assistant button and one person with this Portal's picture: the button, the person, then the camera
 * lines and a press-and-hold. Nothing is stored before that. It shows a secret, so it is kept out of screenshots.
 */
@Composable
internal fun RoomLookPairDialog(onDismiss: () -> Unit, onPaired: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val found by produceState<RoomLookFound?>(null) { value = withContext(Dispatchers.IO) { RoomLookPortal.find(context) } }
  var button by remember { mutableStateOf<RoomLookChoice?>(null) }
  var user by remember { mutableStateOf<RoomLookChoice?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  ApprovedSettingsDialog(RoomLookCopy.CONNECT, onDismiss, secure = true) {
    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      val choices = found
      val asker = button
      val allowed = user
      when {
        choices == null -> PairText(RoomLookCopy.FINDING)
        choices is RoomLookFound.Problem -> PairText(RoomLookCopy.problem(choices.why))
        choices is RoomLookFound.Choices && asker == null -> ButtonStep(choices) { button = it }
        choices is RoomLookFound.Choices && allowed == null -> PersonStep(choices) { user = it }
        choices is RoomLookFound.Choices && asker != null && allowed != null -> {
          CameraStep(choices.target)
          HoldToConfirm(RoomLookCopy.HOLD_CONNECT, Modifier.fillMaxWidth()) {
            val person = RoomLookPortal.person(held = true)
            scope.launch {
              val why = pair(context, choices, asker, allowed, person)
              if (why == null) onPaired() else problem = RoomLookCopy.notPaired(why)
            }
          }
        }
      }
      problem?.let { PairText(it) }
      ApprovedSettingsTextButton(RoomLookCopy.NOT_NOW, onDismiss)
    }
  }
}

private suspend fun pair(context: Context, found: RoomLookFound.Choices, button: RoomLookChoice, user: RoomLookChoice,
                         person: RoomLookPerson): RoomLookRefusal? =
    withContext(Dispatchers.IO) { RoomLookPortal.pair(context, found, button, user, person) }

@Composable
private fun PairText(text: String) = Text(text, color = IosLabel, fontSize = 23.sp, lineHeight = 32.sp)

@Composable
private fun PairHelp(text: String) = Text(text, color = IosSecondary, fontSize = 21.sp, lineHeight = 29.sp)

@Composable
private fun ButtonStep(found: RoomLookFound.Choices, onPick: (RoomLookChoice) -> Unit) {
  val helpers = remember(found) { found.buttons.filter(RoomLookFinder::isHelper) }
  var all by remember(found) { mutableStateOf(false) }
  PairText(RoomLookCopy.PICK_BUTTON)
  PairHelp(if (found.buttons.isEmpty()) RoomLookCopy.NO_BUTTONS else RoomLookCopy.PICK_BUTTON_HELP)
  ChoiceCard(if (all) found.buttons else helpers, showId = true, onPick)
  if (!all && helpers.size < found.buttons.size) ApprovedSettingsTextButton(RoomLookCopy.OTHER_BUTTONS) { all = true }
}

@Composable
private fun PersonStep(found: RoomLookFound.Choices, onPick: (RoomLookChoice) -> Unit) {
  PairText(RoomLookCopy.PICK_PERSON)
  PairHelp(if (found.people.isEmpty()) RoomLookCopy.NO_PEOPLE else RoomLookCopy.PICK_PERSON_HELP)
  ChoiceCard(found.people, showId = false, onPick)
  if (found.tokenUserLeftOut) PairHelp(RoomLookCopy.TOKEN_USER)
}

@Composable
private fun ChoiceCard(choices: List<RoomLookChoice>, showId: Boolean, onPick: (RoomLookChoice) -> Unit) {
  if (choices.isEmpty()) return
  Card {
    choices.forEachIndexed { i, choice ->
      if (i > 0) Divider()
      NavRow(choice.name, subLabel = if (showId) choice.id else "") { onPick(choice) }
    }
  }
}

@Composable
private fun CameraStep(target: RoomLookTarget) {
  val portal = FleetConfig.name(LocalContext.current)
  var added by remember { mutableStateOf(false) }
  val lines = remember(target, portal, added) { RoomLookCopy.cameraLines(target, portal, added) }
  val qr by produceState<Bitmap?>(null, lines) { value = withContext(Dispatchers.Default) { lanSetupQr(lines, QR_PX, QR_MARGIN) } }
  PairText(RoomLookCopy.CAMERA)
  PairHelp(RoomLookCopy.CAMERA_HELP)
  if (added) PairHelp(RoomLookCopy.CAMERA_ADD_HELP)
  Box(Modifier.size(QR_SIZE).background(Color.White)) {
    qr?.let { Image(it.asImageBitmap(), contentDescription = RoomLookCopy.CAMERA_QR, modifier = Modifier.fillMaxSize()) }
  }
  Text(lines, color = IosSecondary, fontSize = 18.sp, lineHeight = 26.sp, fontFamily = FontFamily.Monospace)
  ApprovedSettingsTextButton(if (added) RoomLookCopy.CAMERA_NEW else RoomLookCopy.CAMERA_ADD) { added = !added }
}

/** "Forget Home Assistant for pictures", with its question. [onDone] gets what to tell. */
@Composable
internal fun RoomLookForgetRow(onDone: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var asking by remember { mutableStateOf(false) }
  var working by remember { mutableStateOf(false) }
  NavRow(RoomLookCopy.FORGET, value = if (working) RoomLookCopy.FORGETTING else "", subLabel = RoomLookCopy.FORGET_HELP,
      enabled = !working) { asking = true }
  if (asking) ApprovedSettingsDialog(RoomLookCopy.FORGET_TITLE, onDismiss = { asking = false }, help = RoomLookCopy.FORGET_HELP) {
    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      PrimaryPillButton(RoomLookCopy.FORGET_NOW) {
        asking = false
        working = true
        scope.launch {
          val result = withContext(Dispatchers.IO) { RoomLookPortal.forget(context) }
          working = false
          onDone(RoomLookCopy.forgotten(result))
        }
      }
      ApprovedSettingsTextButton(RoomLookCopy.NOT_NOW) { asking = false }
    }
  }
}
