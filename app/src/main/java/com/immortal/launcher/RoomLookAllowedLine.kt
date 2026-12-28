/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** The end can move (quiet hours changed) and passes by itself, so the line is read again this often while it shows. */
private const val REFRESH_MS = 10_000L

/** "Pictures allowed until 6:00 PM", or null. Costs nothing while pictures aren't allowed. */
@Composable
internal fun rememberRoomLookLine(): String? {
  val allowed by RoomLookPortal.allowed.collectAsState()
  if (!allowed) return null
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  var line by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(owner) {
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        line = RoomLookPortal.line(context)
        delay(REFRESH_MS)
      }
    }
  }
  return line
}

/** The line on Home, drawn like the Who's there? pill. */
@Composable
internal fun RoomLookHomeLine(modifier: Modifier = Modifier) {
  val line = rememberRoomLookLine() ?: return
  val shape = RoundedCornerShape(28.dp)
  Row(modifier.height(56.dp).clip(shape).background(ApprovedHomePalette.Card).approvedOutline(shape).padding(horizontal = 20.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    WhosThereGlyph(WtGlyph.CAMERA, ApprovedHomePalette.Secondary, 28.dp)
    Text(line, color = ApprovedHomePalette.Text, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
  }
}

/**
 * The line on the photos, over [PhotoFrameController]'s views, in [PhotoFramePreviewActivity] and in the system screensaver
 * ([PhotoDreamService]), where the permission runs on but a press is refused. It
 * follows [RoomLookPortal.allowed] while its window is there and drifts against burn-in.
 */
internal object RoomLookFrameLine {
  private const val TEXT_SP = 22f
  private const val INSET_DP = 20

  fun view(context: Context): View {
    val text = PhotoFrameViews(context).text(TEXT_SP, Color.WHITE, light = false)
    text.visibility = View.GONE
    text.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
      private var job: Job? = null
      override fun onViewAttachedToWindow(v: View) {
        job?.cancel()
        job = CoroutineScope(Dispatchers.Main).launch { RoomLookPortal.allowed.collectLatest { follow(text, it) } }
      }
      override fun onViewDetachedFromWindow(v: View) {
        job?.cancel()
        job = null
      }
    })
    return text
  }

  fun layoutParams(context: Context): FrameLayout.LayoutParams = FrameLayout.LayoutParams(PhotoFrameViews.WRAP,
      PhotoFrameViews.WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = PhotoFrameViews(context).dp(INSET_DP) }

  private suspend fun follow(text: TextView, allowed: Boolean) {
    var line = if (allowed) RoomLookPortal.line(text.context) else null
    while (line != null) {
      text.text = line
      text.visibility = View.VISIBLE
      drift(text)
      delay(REFRESH_MS)
      line = RoomLookPortal.line(text.context)
    }
    text.visibility = View.GONE
  }

  private fun drift(text: TextView) {
    val reach = PhotoFrameViews(text.context).dp(WakeListeningDotStyle.DRIFT_DP).toFloat()
    val on = ScreensaverConfig.load(text.context).antiBurnIn
    val shift = AntiBurnIn.overlayShift(visible = true, enabled = on, nowMs = System.currentTimeMillis(), maxPx = reach) ?: return
    text.translationX = shift.x
    text.translationY = shift.y
  }
}
