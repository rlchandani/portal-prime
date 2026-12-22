/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.jarvis.wake.WakeHere
import com.immortal.launcher.jarvis.wake.WakeMute
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import java.util.TimeZone
import kotlinx.coroutines.delay

/**
 * "Hey Jarvis on this Portal" (owner request 2026-12-04): long-press the Jarvis orb or the header mic to
 * mute the wake word here for an hour, until the morning, or until turned back on. Portal-local; a timed
 * mute ends by itself. Tapping the mic still talks to Jarvis.
 */
class JarvisMuteActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    applyToolsDisplayBars(this)
    setContent { ProvideHearthpaneTouchTargets { JarvisMuteSheet(onDone = ::finish) } }
  }

  companion object {
    fun open(context: Context) {
      runCatching {
        context.startActivity(Intent(context, JarvisMuteActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
      }.onFailure { Log.w("ImmortalJarvisMute", "mute sheet could not open", it) }
    }
  }
}

private val Sheet = Color(0xFF24262B)
private val Edge = Color(0xFF3E4048)
private val Muted = Color(0xFFEEC184)
private val Live = Color(0xFF66C49E)
private val Ink = Color(0xFF182C39)

@Composable
private fun JarvisMuteSheet(onDone: () -> Unit) {
  val context = LocalContext.current
  remember { WakeMute.current(context) }
  val until by WakeMute.mutedUntil.collectAsState()
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(15_000) } }
  val muted = WakeMute.isMuted(until, now)
  val on = remember { WakeHere.allowed(context) }
  val use24 = remember { android.text.format.DateFormat.is24HourFormat(context) }
  val morning = remember(now) {
    val at = WakeMute.until(WakeMute.Choice.MORNING, now)
    val fmt = java.text.SimpleDateFormat(if (use24) "HH:mm" else "h:mm a", java.util.Locale.getDefault())
    fmt.format(java.util.Date(at))
  }
  Box(Modifier.fillMaxSize().background(Color(0xCC14161B))
      .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button,
          onClickLabel = "Close", onClick = onDone),
      contentAlignment = Alignment.Center) {
    Surface(color = Sheet, shape = RoundedCornerShape(36.dp), border = BorderStroke(1.dp, Edge),
        modifier = Modifier.width(760.dp).blockScrimTaps()) {
      Column(Modifier.padding(horizontal = 52.dp, vertical = 44.dp)) {
        Text("Hey Jarvis on this Portal", color = Color.White, fontSize = 38.sp, lineHeight = 48.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Box(Modifier.size(12.dp).clip(CircleShape).background(if (muted || !on) Muted else Live))
          Text(if (on) WakeMute.label(until, now, TimeZone.getDefault(), use24)
              else if (WakeHere.isOn(context)) "Switched off for this Portal by whoever manages it."
              else "Hey Jarvis is off here. Turn it on in Settings › Jarvis.", color = Color(0xFFD6D6D6), fontSize = 24.sp)
        }
        // Muting a microphone that is already off changes nothing, and "Listening" here would be untrue.
        if (!on) return@Column
        Spacer(Modifier.height(32.dp))
        if (muted) {
          MuteOption("Turn Hey Jarvis back on", primary = true) { WakeMute.unmute(context); onDone() }
          Spacer(Modifier.height(14.dp))
        }
        MuteOption(WakeMute.Choice.HOUR.label) { WakeMute.mute(context, WakeMute.Choice.HOUR); onDone() }
        Spacer(Modifier.height(14.dp))
        MuteOption("${WakeMute.Choice.MORNING.label} · $morning") { WakeMute.mute(context, WakeMute.Choice.MORNING); onDone() }
        Spacer(Modifier.height(14.dp))
        MuteOption(WakeMute.Choice.UNTIL_ON.label) { WakeMute.mute(context, WakeMute.Choice.UNTIL_ON); onDone() }
        Spacer(Modifier.height(26.dp))
        Text("Only this Portal stops listening for “Hey Jarvis”. Tapping the mic still talks to Jarvis.",
            color = Color(0xFF8E9097), fontSize = 20.sp, lineHeight = 28.sp)
      }
    }
  }
}

@Composable
private fun MuteOption(label: String, primary: Boolean = false, onClick: () -> Unit) {
  val shape = RoundedCornerShape(20.dp)
  Box(Modifier.fillMaxWidth().heightIn(min = 80.dp).clip(shape)
      .background(if (primary) Color.White else Color.White.copy(alpha = .08f))
      .tvFocusable(shape, focusScale = 1f, ringColor = Muted, onClick = onClick)
      .padding(horizontal = 28.dp), contentAlignment = Alignment.CenterStart) {
    Text(label, color = if (primary) Ink else Color.White, fontSize = 26.sp, fontWeight = FontWeight.Medium)
  }
}
