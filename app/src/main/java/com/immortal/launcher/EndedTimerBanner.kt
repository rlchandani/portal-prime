/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Home's silent line about timers that ended while this Portal was off ([EndedTimers]); OK clears it. */
@Composable
internal fun EndedTimerBanner(modifier: Modifier = Modifier) {
  val all by EndedTimers.known.collectAsState()
  val known = all ?: return
  if (known.timers.all { it.seen }) return
  var waited by remember(known.sinceElapsedMs) { mutableStateOf(false) }
  LaunchedEffect(known.sinceElapsedMs) {
    delay(EndedTimers.waitMs(known, SystemClock.elapsedRealtime()))
    waited = true
  }
  if (!waited) return
  val timers by SharedTimers.timers.collectAsState()
  val clock by rememberHomeClock()
  val nowMs = clock.time
  val shown = EndedTimers.shown(known.timers, timers, nowMs).ifEmpty { return }
  // A due reminder or a missed alarm has the same place and goes first.
  val reminder by ReminderAlerts.alert.collectAsState()
  val alarms by AlarmLedgerStore.ledger.collectAsState()
  if (reminder != null || !alarms?.recentMissed(nowMs).isNullOrEmpty()) return
  val guests by GuestMode.state.collectAsState()
  val use24 = rememberUse24HourClock()
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  ApprovedHomeSurface(modifier.padding(bottom = 120.dp).widthIn(max = 980.dp), radius = 36.dp) {
    Row(Modifier.padding(horizontal = 32.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp)) {
      Box(Modifier.size(72.dp).clip(RoundedCornerShape(36.dp)).background(ApprovedHomePalette.Chrome),
          contentAlignment = Alignment.Center) {
        ApprovedHomeIcon("bell", Modifier.size(36.dp), ApprovedHomePalette.Accent)
      }
      Text(EndedTimers.text(shown, guests.isOn(nowMs), use24), color = ApprovedHomePalette.Text,
          fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, maxLines = 5, overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false))
      ApprovedHomePillButton("OK") {
        scope.launch(Dispatchers.IO) {
          runCatching { EndedTimers.seen(context, shown, nowMs) }
              .onFailure { Log.w("HearthpaneTimers", "ended timers not cleared", it) }
        }
      }
    }
  }
}
