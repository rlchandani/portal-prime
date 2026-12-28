/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import kotlinx.coroutines.withTimeoutOrNull

/** The in-person button: a 2 s press-and-hold ([CallInPerson.HOLD_MS]) that fills as it is held. A tap does nothing. */
@Composable
internal fun HoldToConfirm(modifier: Modifier = Modifier, onHeld: () -> Unit) = HoldToConfirm(HOLD_LABEL, modifier, onHeld)

/** The same button with its own words, for something that isn't turned on. */
@Composable
internal fun HoldToConfirm(label: String, modifier: Modifier = Modifier, onHeld: () -> Unit) {
  val p = LocalApprovedPalette.current
  val held by rememberUpdatedState(onHeld)
  var holding by remember { mutableStateOf(false) }
  val fill by animateFloatAsState(if (holding) 1f else 0f, tween(if (holding) CallInPerson.HOLD_MS.toInt() else RESET_MS), label = "hold")
  Box(modifier.height(Sizes.primaryTarget).background(p.surface2, RoundedCornerShape(50))
      .semantics { role = Role.Button; contentDescription = label }
      .pointerInput(Unit) {
        detectTapGestures(onPress = {
          holding = true
          val released = withTimeoutOrNull(CallInPerson.HOLD_MS) { tryAwaitRelease() }
          holding = false
          if (released == null) held()
        })
      }) {
    Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(CallColors.Ok, RoundedCornerShape(50)))
    Text(if (holding) "Keep holding…" else label, color = if (fill > HALF) Color.White else p.text,
        fontSize = Sizes.actionButton, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.Center))
  }
}

private const val HOLD_LABEL = "Hold for 2 seconds to turn on"
private const val RESET_MS = 150
private const val HALF = 0.5f
