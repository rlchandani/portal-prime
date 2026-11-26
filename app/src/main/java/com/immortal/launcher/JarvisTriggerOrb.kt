/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.immortal.launcher.jarvis.wake.HearthpaneWake
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The tap-to-talk Jarvis orb. Tokens, not magic numbers: colours reuse [HearthpaneMark]'s ember and the Control
 * Center glass ([CcDark]); the pill shape reuses [CcStyle.Pill]. Kept deliberately small — this draws over an
 * always-on panel and the weaker Mini, so nothing animates at rest.
 */
internal object JarvisOrbStyle {
  /** The visible ember dot — a touch bigger than the top listening dot so it reads as an action, not a status. */
  val DotSize = 16.dp
  /** Frosted-pill padding around the dot. */
  val Backdrop = 44.dp
  /** The box the orb is centred in; leaves room for the soft glow to fade out. */
  val Box = 72.dp
  /** Inset of that box from the screen's bottom-end corner, matching the top dot's own inset ([WakeListeningDotStyle]). */
  const val INSET_DP = 14
  /** 1 dp hairline on the glass, as Control Center cards use in the dark theme. */
  val Edge = 1.dp
  /** Dimmed over the screensaver so it stays tappable without first waking the frame. */
  const val DREAM_ALPHA = .5f
  /** The brief "activating" pulse on tap. */
  const val PULSE_SCALE = 1.16f
  const val PULSE_IN_MS = 120
  const val PULSE_OUT_MS = 260
  /** The listening ring that breathes only while "Hey Jarvis" is actually being heard. */
  const val RING_MS = 1300
  val RingStroke = 2.dp
  /** The glow is a little stronger while listening. */
  const val GLOW_LISTEN_BOOST = 1.6f
}

/**
 * A resting amber dot on a frosted-glass pill, bottom-end on every launcher surface. Always tappable; a tap plays a
 * short pulse and opens Jarvis's companion card via the same path as a wake ([JarvisHandoff.launch]). It also reuses
 * [HearthpaneWake.listening] — the very signal behind the top ember dot — to breathe a soft ring while the wake word
 * is being heard, so the orb doubles as the listening indicator without touching that dot's own rendering.
 *
 * Motion is draw-phase only (pulse via [graphicsLayer], ring read inside [drawBehind]); the ring loop runs solely
 * while listening, so an idle orb costs nothing per frame.
 */
@Composable
internal fun JarvisTriggerOrb(dimmed: Boolean, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val listening by HearthpaneWake.listening.collectAsState()
  val scope = rememberCoroutineScope()
  val pulse = remember { Animatable(1f) }
  val ring = remember { Animatable(0f) }

  // Loop the ring only while really listening; snap it away otherwise so nothing animates at rest.
  LaunchedEffect(listening) {
    if (!listening) { ring.snapTo(0f); return@LaunchedEffect }
    while (isActive) {
      ring.snapTo(0f)
      ring.animateTo(1f, tween(JarvisOrbStyle.RING_MS))
    }
  }

  val contentAlpha = if (dimmed) JarvisOrbStyle.DREAM_ALPHA else 1f

  Box(
      modifier
          .size(JarvisOrbStyle.Box)
          .semantics { contentDescription = "Talk to Jarvis" }
          .graphicsLayer {
            alpha = contentAlpha
            scaleX = pulse.value
            scaleY = pulse.value
          }
          .drawBehind {
            val baseR = JarvisOrbStyle.Backdrop.toPx() / 2f
            val boost = 1f + (JarvisOrbStyle.GLOW_LISTEN_BOOST - 1f) * ring.value
            val glowR = baseR * HearthpaneMark.GLOW_REACH
            drawCircle(
                Brush.radialGradient(
                    listOf(
                        HearthpaneMark.EmberLight.copy(alpha = HearthpaneMark.GLOW_ALPHA * boost),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = glowR,
                ),
                radius = glowR,
                center = center,
            )
            val p = ring.value
            if (p > 0f) {
              drawCircle(
                  color = HearthpaneMark.Ember.copy(alpha = (1f - p) * 0.55f),
                  radius = baseR * (1f + p * 0.45f),
                  style = Stroke(JarvisOrbStyle.RingStroke.toPx()),
                  center = center,
              )
            }
          }
          .clickable(role = Role.Button, onClickLabel = "Talk to Jarvis") {
            scope.launch {
              pulse.animateTo(JarvisOrbStyle.PULSE_SCALE, tween(JarvisOrbStyle.PULSE_IN_MS))
              pulse.animateTo(1f, tween(JarvisOrbStyle.PULSE_OUT_MS))
            }
            JarvisHandoff.launch(context)
          },
      contentAlignment = Alignment.Center,
  ) {
    Box(
        Modifier
            .size(JarvisOrbStyle.Backdrop)
            .clip(CcStyle.Pill)
            .background(CcDark.glass)
            .border(JarvisOrbStyle.Edge, CcDark.cardEdge, CcStyle.Pill),
        contentAlignment = Alignment.Center,
    ) {
      Box(
          Modifier
              .size(JarvisOrbStyle.DotSize)
              .background(
                  Brush.verticalGradient(listOf(HearthpaneMark.EmberLight, HearthpaneMark.Ember)),
                  HearthpaneMark.GlyphShape,
              ),
      )
    }
  }
}
