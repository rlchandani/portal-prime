/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.immortal.launcher.ui.theme.PortalPrimeTheme
import java.text.DateFormatSymbols
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Set the wake-up alarm: time, which days, and a label. Opened from Tools. */
class AlarmSettingsActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent { PortalPrimeTheme(darkTheme = false) { AlarmScreen() } }
  }
}

private val ALARM_DAY_LABELS =
    listOf(
        Calendar.MONDAY to "M", Calendar.TUESDAY to "T", Calendar.WEDNESDAY to "W",
        Calendar.THURSDAY to "T", Calendar.FRIDAY to "F", Calendar.SATURDAY to "S",
        Calendar.SUNDAY to "S")

@Composable
private fun AlarmScreen() {
  val activity = LocalContext.current as? Activity
  SettingsScaffold(
      title = "Alarm",
      subtitle = "Wake to a gentle chime at a set time. Pick the days it should repeat.",
      onBack = { activity?.finish() },
  ) {
    AlarmContent()
  }
}

/** The alarm editor body, shared by the standalone [AlarmScreen] popup and the in-page Tools overlay. */
@Composable
internal fun AlarmContent() {
  val context = LocalContext.current
  val application = context.applicationContext
  val owner = LocalLifecycleOwner.current
  val pageActive = LocalApprovedLauncherPageActive.current
  val editor = remember(application) { alarmSettingsEditor(application) }
  var config by remember(editor) { mutableStateOf(editor.snapshot) }
  var unread by remember(editor) { mutableStateOf(editor.unread) }
  val scope = rememberCoroutineScope()
  val saving = remember(editor) { Mutex() }
  // Saving re-arms every alarm through AlarmManager: off the main thread and one at a time, as Tools does.
  fun edit(change: AlarmSettingsEditor.() -> AlarmConfig.Config) {
    scope.launch {
      config = try {
        saving.withLock { withContext(Dispatchers.IO) { editor.change() } }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("ImmortalAlarm", "couldn't save the alarm", e)
        if (e is AlarmSilencedException) Toast.makeText(application, ShownAlarm.SILENCED, Toast.LENGTH_LONG).show()
        else Toast.makeText(application, "Couldn’t save the alarm. Try again.", Toast.LENGTH_SHORT).show()
        withContext(Dispatchers.IO) { editor.refresh() }
      }
      unread = editor.unread
    }
  }
  DisposableEffect(application, owner, editor, pageActive) {
    var active = false
    var stopObserving: (() -> Unit)? = null
    fun refresh() {
      if (!active) return
      config = editor.refresh()
      unread = editor.unread
    }
    fun stop() {
      active = false
      stopObserving?.invoke()
      stopObserving = null
    }
    fun start() {
      if (active || !pageActive) return
      active = true
      // Subscribe before readback, including a one-shot that fired while this page was paused.
      stopObserving = AlarmConfig.observeSnapshot(application, ::refresh)
      refresh()
    }
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> start()
        Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> stop()
        else -> Unit
      }
    }
    owner.lifecycle.addObserver(observer)
    if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) start()
    onDispose {
      owner.lifecycle.removeObserver(observer)
      stop()
    }
  }
  val enabled = config.enabled
  val hour = config.hour
  val minute = config.minute
  val days = config.days
  val locale = Locale.getDefault()
  val weekdayNames = remember(locale) { DateFormatSymbols(locale).weekdays }
  val repeatNote = remember(days, weekdayNames) {
    when {
      days.isEmpty() -> "No repeat days selected. Rings once when enabled."
      ALARM_DAY_LABELS.all { it.first in days } -> "Repeats every day."
      days == setOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
          Calendar.THURSDAY, Calendar.FRIDAY) -> "Repeats on weekdays."
      days == setOf(Calendar.SATURDAY, Calendar.SUNDAY) -> "Repeats on weekends."
      else -> "Repeats on " + ALARM_DAY_LABELS.filter { it.first in days }
          .joinToString(", ") { weekdayNames[it.first] } + "."
    }
  }

  Column {
      // One card, as in the approved mock: the switch, its time and its days belong together.
      ApprovedSettingsSectionLabel("Alarm")
      Card {
        ToggleRow("Alarm", enabled) { on -> edit { setEnabled(on) } }
        Divider()
        ApprovedClockTimeSetting(
            title = "Alarm time",
            value = hour * 60 + minute,
            help = "Choose when this alarm rings.",
            enabled = !unread,
            onApply = { minutes -> edit { setTime(minutes / 60, minutes % 60) } },
        )
        Divider()
        SettingsDayChipsRow("Repeat", ALARM_DAY_LABELS, days, weekdayNames, enabled = !unread) { day -> edit { toggleDay(day) } }
      }
      FooterNote(repeatNote)

      if (unread) SettingsStatusLine(ShownAlarm.UNREAD)
      AlarmStatusLines(pageActive, next = !unread)
    }
}

/**
 * What will really ring: a snooze, a missed alarm, the next of every alarm (not only this page's) and the others on.
 * [next] is false when the main alarm can't be read, as the next ring isn't known then.
 */
@Composable
private fun AlarmStatusLines(pageActive: Boolean, next: Boolean) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  val facts by rememberAlarmFacts(pageActive)
  val f = facts ?: return
  AlarmWords.snoozed(f)?.let { text ->
    Spacer(Modifier.height(16.dp))
    Card { NavRow(text, value = "Turn off") { scope.turnOffSnoozes(context) } }
  }
  AlarmWords.missed(f)?.let { text ->
    Spacer(Modifier.height(16.dp))
    Card { NavRow(text, value = "OK") { scope.markMissedSeen(context) } }
  }
  AlarmWords.refusals(f).forEach { SettingsStatusLine(it) }
  if (next) AlarmWords.next(f)?.let { SettingsStatusLine(it) }
  AlarmWords.others(f)?.let { SettingsStatusLine(it) }
}
