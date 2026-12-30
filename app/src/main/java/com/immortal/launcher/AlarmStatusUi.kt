/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every alarm, snooze and missed alarm, kept current while shown; null until the first read. */
@Composable
internal fun rememberAlarmFacts(active: Boolean = true): State<AlarmWords.Facts?> {
  val context = LocalContext.current.applicationContext
  val ledger by AlarmLedgerStore.ledger.collectAsState()
  val refusals by AlarmRefusals.all.collectAsState()
  var revision by remember { mutableIntStateOf(0) }
  DisposableEffect(context, active) {
    val stopMain = if (active) AlarmConfig.observeSnapshot(context) { revision++ } else null
    val stopMore = if (active) MoreAlarms.observe(context) { revision++ } else null
    val stopSkips = if (active) AlarmSkipConfig.observe(context) { revision++ } else null
    onDispose { stopMain?.invoke(); stopMore?.invoke(); stopSkips?.invoke() }
  }
  return produceState<AlarmWords.Facts?>(null, active, revision, ledger, refusals, ClockChangeAlarms.revision) {
    while (active) {
      try {
        value = withContext(Dispatchers.IO) { AlarmWords.facts(context) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("ImmortalAlarm", "alarms unreadable", e)
      }
      delay(homeAlarmWidgetRefreshDelayMs(System.currentTimeMillis()))
    }
  }
}

/** Ends every pending snooze (the alarms' own schedules stay). */
internal fun CoroutineScope.turnOffSnoozes(context: Context) = launch(Dispatchers.IO) {
  runCatching { AlarmLedgerStore.load(context).snoozes.keys.forEach { AlarmScheduler.cancelSnooze(context, it) } }
      .onFailure { Log.w("ImmortalAlarm", "snooze not turned off", it) }
}

internal fun CoroutineScope.markMissedSeen(context: Context) = launch(Dispatchers.IO) {
  runCatching { MissedAlarms.seen(context) }.onFailure { Log.w("ImmortalAlarm", "missed alarm not cleared", it) }
}

/** Home's note that an alarm rang unanswered, or was due while the Portal was off. OK clears it everywhere. */
@Composable
internal fun MissedAlarmBanner(modifier: Modifier = Modifier) {
  val context = LocalContext.current.applicationContext
  val ledger by AlarmLedgerStore.ledger.collectAsState()
  if (ledger?.missed.isNullOrEmpty()) return
  val facts by rememberAlarmFacts()
  val f = facts ?: return
  val missed = f.ledger.recentMissed(f.nowMs).ifEmpty { return }
  val scope = rememberCoroutineScope()
  ApprovedHomeSurface(modifier.padding(bottom = 120.dp).widthIn(max = 980.dp), radius = 36.dp) {
    Row(Modifier.padding(horizontal = 32.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp)) {
      Box(Modifier.size(72.dp).clip(RoundedCornerShape(36.dp)).background(ApprovedHomePalette.Chrome),
          contentAlignment = Alignment.Center) {
        ApprovedHomeIcon("bell", Modifier.size(36.dp), ApprovedHomePalette.Accent)
      }
      Column(Modifier.weight(1f, fill = false)) {
        Text(if (missed.size == 1) "Missed alarm" else "Missed alarms", color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp, maxLines = 1)
        missed.forEach {
          Text("${it.label.ifBlank { "Alarm" }} · ${AlarmWords.dayAndTime(it.atMs, f.nowMs, f.use24, f.zone)}",
              color = ApprovedHomePalette.Text, fontSize = 28.sp, lineHeight = 36.sp,
              fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
      ApprovedHomePillButton("OK") { scope.markMissedSeen(context) }
    }
  }
}
