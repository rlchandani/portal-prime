/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Intent
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.theme.PortalPrimeTheme
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Full-screen ringing screen shown by [AlarmReceiver] at the alarm time. Displays a live
 * clock and the alarm label over the lock screen, with big Dismiss and Snooze targets.
 */
class AlarmRingActivity : ComponentActivity() {
  companion object {
    const val EXTRA_LABEL = "alarm_label"
    /** Long enough for [AlarmScheduler.recover] to ring again after a crash; then a screen without a ring closes. */
    private const val ORPHAN_MS = 30_000L

    /** No user action: the call page under it must be able to tell an alarm from somebody leaving ([CallUnderWaking]). */
    internal fun intent(context: Context, ring: AlarmRinging.Ring): Intent = Intent(context, AlarmRingActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        .putExtra(EXTRA_LABEL, ring.label)
        .putExtra(AlarmRinging.EXTRA_ID, ring.id)
  }
  private var preview = false
  private var label = "Alarm"
  private var alarmId = MoreAlarms.MAIN_ID

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    preview = intent.getBooleanExtra("tools_preview", false)
    if (preview) applyToolsDisplayBars(this)
    // Show over the lock screen and wake the device.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    }
    window.addFlags(
        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)

    label = intent.getStringExtra(EXTRA_LABEL) ?: "Alarm"
    alarmId = intent.getIntExtra(AlarmRinging.EXTRA_ID, MoreAlarms.MAIN_ID)
    // Only the preview shows the saved time; a ring must open whatever the settings say.
    val alarm = runCatching { AlarmConfig.load(this) }
        .onFailure { Log.w("ImmortalAlarm", "the main alarm can't be read", it) }.getOrNull()
    val use24 = ImmortalSettings.use24HourClock(this)
    val previewTime = AlarmWords.time(alarm?.hour ?: 7, alarm?.minute ?: 0, use24)
    setContent {
      PortalPrimeTheme(darkTheme = true) {
        CompositionLocalProvider(LocalApprovedPalette provides ApprovedToolsPalette) {
          if (!preview) CloseWhenRingEnds()
          AlarmRingScreen(label, preview, previewTime, use24, onDismiss = ::dismiss, onSnooze = ::snooze)
        }
      }
    }
  }

  override fun onStart() {
    super.onStart()
    if (!preview) CallUnderWaking.pageStarted()
  }

  override fun onStop() {
    if (!preview) CallUnderWaking.pageStopped(isFinishing, isChangingConfigurations)
    super.onStop()
  }

  override fun onResume() {
    super.onResume()
    if (preview) applyToolsDisplayBars(this)
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (preview && hasFocus) applyToolsDisplayBars(this)
  }

  private fun dismiss() {
    if (!preview) AlarmRinging.dismiss(this, force = true)
    finish()
  }

  private fun snooze() {
    if (!preview) AlarmRinging.snooze(this, fallback = AlarmRinging.Ring(alarmId, label, MonotonicMs.now()))
    finish()
  }

  /** A spoken snooze or stop (Jarvis), or nobody answering, ends the ring elsewhere: close this screen with it. */
  @Composable
  private fun CloseWhenRingEnds() {
    LaunchedEffect(Unit) {
      // Rebuilt by the system after a restart, with no ring behind it: don't stay up for ever.
      delay(ORPHAN_MS)
      if (AlarmRinging.current() == null && !isFinishing) finish()
    }
    LaunchedEffect(Unit) {
      var seen = false
      AlarmRinging.ringing.collect { ring ->
        if (ring != null) seen = true else if (seen && !isFinishing) finish()
      }
    }
  }

  // Dismiss/Snooze own ringing cleanup. Activity recreation must preserve the
  // active alert; AlarmSound also has its independent auto-silence.
}

@Composable
private fun AlarmRingScreen(label: String, preview: Boolean, previewTime: String, use24: Boolean, onDismiss: () -> Unit, onSnooze: () -> Unit) {
  BackHandler(onBack = onDismiss)
  var now by remember { mutableStateOf(Date()) }
  LaunchedEffect(preview) {
    while (!preview) {
      now = Date()
      delay(1000)
    }
  }
  val calls by CallNow.flow.collectAsState()
  val call = if (preview) null else calls.call
  val sizes = AlarmRingLayout.of(currentLayoutClass(), inCall = call != null)
  val timeFmt = remember(use24) { SimpleDateFormat(if (use24) "HH:mm" else "h:mm a", Locale.getDefault()) }

  Box(
      modifier = Modifier.fillMaxSize().background(ApprovedToolsPalette.background),
      contentAlignment = Alignment.Center,
  ) {
    Column(Modifier.fillMaxSize()) {
    ToolsDisplayHeader("‹ Alarm", if (preview) "Alarm preview" else label, onDismiss)
    if (call != null) AlarmCallBar(call)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxWidth().weight(1f).padding(32.dp),
    ) {
      Text(
          text = if (preview) previewTime else timeFmt.format(now),
          color = Color.White,
          fontSize = sizes.clock.sp,
          fontWeight = FontWeight.Medium,
          textAlign = TextAlign.Center,
      )
      Spacer(Modifier.height(16.dp))
      Text(
          text = if (preview) "Your alarm is ringing" else label,
          color = Color(0xCCFFFFFF),
          fontSize = 30.sp,
          textAlign = TextAlign.Center,
          maxLines = sizes.labelLines,
          overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
      )
      if (preview) ToolsText("Preview only · no sound or real alarm scheduled", true, Modifier.padding(top = 20.dp))
      // What arrived meanwhile. Above the buttons and at most two short lines, so it never covers or moves past them.
      val notes by RingNotes.notes.collectAsState()
      val waiting = if (preview) emptyList() else remember(notes, now) { RingNotes.shown(notes, MonotonicMs.now()) }
      waiting.take(sizes.notes).forEach { line ->
        Text(line, color = ApprovedToolsPalette.accent, fontSize = 30.sp, lineHeight = 38.sp, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp))
      }
      Spacer(Modifier.height(40.dp))
      androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ToolsButton("Dismiss", primary = true, onClick = onDismiss)
        ToolsButton("Snooze ${AlarmSnooze.MINUTES} minutes", onClick = onSnooze)
      }
    }
    }
  }
}
