/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

// --- "Hey" assistant trigger -------------------------------------------------
// Millennium publishes an exported receiver for this action; the launcher only
// fires it. Release build preferred, debug fallback for sideloaded test devices.
private const val HEY_TRIGGER_ACTION = "com.millennium.TRIGGER_ASSISTANT"
private val HEY_PACKAGES = listOf("com.millennium", "com.millennium.debug")

/** The installed Millennium ("hey") package, release preferred, or null if absent. */
internal fun heyPackage(context: android.content.Context): String? =
    HEY_PACKAGES.firstOrNull { pkg ->
      try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
      } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        false
      }
    }

/** Ask Millennium to activate the user's active assistant (same path as a wake word). */
internal fun fireHey(context: android.content.Context, pkg: String) {
  context.sendBroadcast(Intent(HEY_TRIGGER_ACTION).setPackage(pkg))
}

internal fun jarvisInstalled(context: android.content.Context): Boolean =
    runCatching { context.packageManager.getPackageInfo(JarvisHandoff.PACKAGE, 0); true }.getOrDefault(false)

/** The header mic when Millennium isn't installed: Jarvis's floating card, same chrome as the Millennium mic. */
@Composable
internal fun JarvisHeaderButton(size: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val muted = rememberWakeMuted()
  val ink = ApprovedHomePalette.Text
  // Long-press: "Mute Hey Jarvis on this Portal" (owner request 2026-12-04); a tap still talks to Jarvis.
  Box(Modifier.size(size).clip(CircleShape).background(ApprovedHomePalette.Chrome).approvedOutline(CircleShape)
      .semantics { contentDescription = if (muted) "Ask Jarvis. Hey Jarvis is muted on this Portal" else "Ask Jarvis" }
      .tvFocusable(CircleShape, onLongClick = { JarvisMuteActivity.open(context) }, onClick = onClick),
      contentAlignment = Alignment.Center) {
    MicGlyph(if (muted) ApprovedHomePalette.Text.copy(alpha = .55f) else ApprovedHomePalette.Text)
    if (muted) androidx.compose.foundation.Canvas(Modifier.size(size * .5f)) {
      drawLine(ink, androidx.compose.ui.geometry.Offset(0f, 0f),
          androidx.compose.ui.geometry.Offset(this.size.width, this.size.height), strokeWidth = 3.dp.toPx(),
          cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
  }
}

/** True while "Hey Jarvis" is muted on this Portal; flips back by itself when a timed mute ends. */
@Composable
internal fun rememberWakeMuted(): Boolean {
  val context = androidx.compose.ui.platform.LocalContext.current
  androidx.compose.runtime.remember { com.immortal.launcher.jarvis.wake.WakeMute.current(context) }
  val until by com.immortal.launcher.jarvis.wake.WakeMute.mutedUntil.collectAsState()
  var muted by androidx.compose.runtime.remember(until) {
    androidx.compose.runtime.mutableStateOf(com.immortal.launcher.jarvis.wake.WakeMute.isMuted(until, System.currentTimeMillis()))
  }
  androidx.compose.runtime.LaunchedEffect(until) {
    val left = until - System.currentTimeMillis()
    if (until != Long.MAX_VALUE && left > 0) { kotlinx.coroutines.delay(left); muted = false }
  }
  return muted
}

internal fun triggerJarvis(context: android.content.Context) {
  if (!JarvisHandoff.launch(context))
    android.widget.Toast.makeText(context, "Jarvis couldn’t be opened.",
        android.widget.Toast.LENGTH_LONG).show()
}

/** Millennium's assistant picker (premium: choose which assistant to talk to). */
private const val HEY_PICKER_ACTIVITY = "com.millennium.ui.HeyPickerActivity"

/** Long-press: open Millennium's picker. Falls back to a normal trigger if the
 *  installed Millennium predates the picker (so the gesture is never a dead end). */
internal fun openHeyPicker(context: android.content.Context, pkg: String) {
  val ok =
      runCatching {
            context.startActivity(
                Intent()
                    .setClassName(pkg, HEY_PICKER_ACTIVITY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
          }
          .isSuccess
  if (!ok) fireHey(context, pkg)
}

/** White line-art microphone glyph for the header "hey" button. */
@Composable
internal fun MicGlyph(tint: Color = Color.White) {
  Canvas(modifier = Modifier.size(28.dp)) {
    val w = size.minDimension
    val s = w * 0.08f
    val stroke =
        Stroke(
            width = s,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            join = androidx.compose.ui.graphics.StrokeJoin.Round,
        )
    // Capsule mic body.
    drawRoundRect(
        color = tint,
        topLeft = Offset(w * 0.38f, w * 0.16f),
        size = Size(w * 0.24f, w * 0.40f),
        cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
        style = stroke,
    )
    // Cradle arc hugging the bottom of the body.
    drawArc(
        color = tint,
        startAngle = 20f,
        sweepAngle = 140f,
        useCenter = false,
        topLeft = Offset(w * 0.26f, w * 0.24f),
        size = Size(w * 0.48f, w * 0.48f),
        style = stroke,
    )
    // Stem + base.
    drawLine(tint, Offset(w * 0.5f, w * 0.72f), Offset(w * 0.5f, w * 0.84f), strokeWidth = s)
    drawLine(tint, Offset(w * 0.38f, w * 0.84f), Offset(w * 0.62f, w * 0.84f), strokeWidth = s)
  }
}
