/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets

/**
 * The asked room's "Family Area wants to listen in" dialog (owner-approved mock a1-dialog, 2026-12-04).
 * Opened over whatever is showing, like an incoming call; closes the moment the request is answered,
 * cancelled by the asker or the minute runs out. Allow also brings Hearthpane's Home to the front:
 * on these Portals only the app in front can use the microphone.
 */
class IntercomAskActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) { setShowWhenLocked(true); setTurnScreenOn(true) }
    @Suppress("DEPRECATION")
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
    applyToolsDisplayBars(this)
    setContent {
      ProvideHearthpaneTouchTargets {
        val incoming by IntercomAsk.incoming.collectAsState()
        val shown = incoming
        LaunchedEffect(shown) { if (shown == null) finish() }
        if (shown != null) IntercomAskDialog(shown, onDecline = { IntercomAsk.decline(this) }, onAllow = ::allow)
      }
    }
  }

  private fun allow() {
    // Home comes to the front only for a broadcast: over a call it would end the call.
    if (IntercomAsk.allow(this)) runCatching {
      startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(packageName)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }.onFailure { Log.w(TAG, "could not bring Home to the front", it) }
    finish()
  }

  companion object {
    private const val TAG = "ImmortalIntercomAsk"

    fun open(context: Context) {
      runCatching {
        context.startActivity(Intent(context, IntercomAskActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
      }.onFailure { Log.w(TAG, "listen request could not open", it) }
    }
  }
}

/** Shows the request like an incoming call (dream closed, screen woken, one soft chime) and the banner. */
internal object IntercomAskUi : IntercomAsk.Presenter {
  override fun showRequest(context: Context, incoming: IntercomAsk.Incoming) {
    // Unlike a call, a listening request can go unanswered: it never opens over an alarm or the sunrise light.
    if (ScreenOwner.interrupting() != null) { Log.i("ImmortalIntercomAsk", "an alarm has the screen; request not shown"); return }
    runCatching { ImmortalDreamNavigation.dismissForNavigation() }
    ScreenControl.wake(context)
    runCatching { CallRinger.chime(context) }.onFailure { Log.w("ImmortalIntercomAsk", "chime failed", it) }
    IntercomAskActivity.open(context)
  }

  override fun onAirChanged(context: Context, onAir: IntercomAsk.OnAir?) {
    if (onAir != null) IntercomOnAirOverlay.show(onAir) else IntercomOnAirOverlay.hide()
  }
}

private val SheetColor = Color(0xFF24262B)
private val SheetEdge = Color(0xFF3E4048)
private val Teal = Color(0xFFB4DCD0)
private val Green = Color(0xFF66C49E)
private val Secondary = Color(0xFFB8B8B8)
private val Faint = Color(0xFF8E9097)
private val Ink = Color(0xFF182C39)

@Composable
private fun IntercomAskDialog(incoming: IntercomAsk.Incoming, onDecline: () -> Unit, onAllow: () -> Unit) {
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(incoming.sid) { while (true) { now = System.currentTimeMillis(); delay(250) } }
  val left = ((incoming.deadlineMs - now).coerceAtLeast(0) / 1000f)
  val use24 = rememberUse24HourClock()
  val askedAt = remember(incoming.sid, use24) {
    HouseholdClock.time(incoming.deadlineMs - IntercomAskBook.ANSWER_WINDOW_MS, use24)
  }
  // Android 10 cannot blur another app's window; a deep dim keeps the sheet the only thing to read.
  Box(Modifier.fillMaxSize().background(Color(0xE014161B)), contentAlignment = Alignment.Center) {
    Surface(color = SheetColor, shape = RoundedCornerShape(40.dp), border = BorderStroke(1.dp, SheetEdge),
        modifier = Modifier.width(900.dp)) {
      Column(Modifier.padding(start = 64.dp, end = 64.dp, top = 56.dp, bottom = 48.dp),
          horizontalAlignment = Alignment.CenterHorizontally) {
        AskAvatar(fraction = left / (IntercomAskBook.ANSWER_WINDOW_MS / 1000f))
        Spacer(Modifier.height(30.dp))
        Text("${incoming.fromName.uppercase()} · INTERCOM", color = Teal, fontSize = 22.sp, letterSpacing = 3.sp,
            fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(14.dp))
        Text("${incoming.fromName} wants to listen in", color = Color.White, fontSize = 46.sp, lineHeight = 56.sp,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        Text("If you allow, this room's microphone plays on the ${incoming.fromName} Portal until either of you stops.",
            color = Secondary, fontSize = 24.sp, lineHeight = 36.sp, textAlign = TextAlign.Center,
            modifier = Modifier.width(720.dp))
        Spacer(Modifier.height(30.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
          AskFact("Microphone only · no camera", mic = true)
          AskFact("Nothing is recorded")
          AskFact("Stop any time")
        }
        Spacer(Modifier.height(40.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
          AskButton("Decline", Color.White.copy(alpha = .08f), Color.White, Modifier.weight(1f), onDecline)
          AskButton("Allow", Color.White, Ink, Modifier.weight(1f), onAllow)
        }
        Spacer(Modifier.height(22.dp))
        Text("Asked at $askedAt · closes on its own in ${IntercomAskBook.clock(left.toLong())}", color = Faint, fontSize = 20.sp)
      }
    }
  }
}

@Composable
private fun AskAvatar(fraction: Float) {
  Box(Modifier.size(168.dp), contentAlignment = Alignment.Center) {
    Canvas(Modifier.fillMaxSize()) {
      val stroke = 7.dp.toPx()
      val inset = stroke / 2
      val arc = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
      val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
      drawArc(Color.White.copy(alpha = .14f), 0f, 360f, false, topLeft, arc, style = Stroke(stroke))
      drawArc(Green, -90f, 360f * fraction.coerceIn(0f, 1f), false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
    }
    Box(Modifier.size(140.dp).clip(CircleShape)
        .background(Brush.radialGradient(listOf(Color(0xFF3B5A51), Color(0xFF22342F)))),
        contentAlignment = Alignment.Center) {
      ApprovedIcon("tv", Modifier.size(72.dp), Teal)
    }
  }
}

@Composable
private fun AskFact(text: String, mic: Boolean = false) {
  Row(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = .06f))
      .padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    if (mic) ApprovedIcon("mic", Modifier.size(22.dp), Color(0xFFD6D6D6))
    Text(text, color = Color(0xFFD6D6D6), fontSize = 20.sp)
  }
}

@Composable
private fun AskButton(label: String, background: Color, content: Color, modifier: Modifier, onClick: () -> Unit) {
  val shape = RoundedCornerShape(22.dp)
  Box(modifier.heightIn(min = 88.dp).clip(shape).background(background)
      .tvFocusable(shape, focusScale = 1f, ringColor = Teal, onClick = onClick),
      contentAlignment = Alignment.Center) {
    Text(label, color = content, fontSize = 28.sp, fontWeight = FontWeight.Medium)
  }
}
