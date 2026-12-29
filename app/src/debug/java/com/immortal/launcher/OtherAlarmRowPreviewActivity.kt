/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.immortal.launcher.jarvis.AlarmDays
import com.immortal.launcher.ui.theme.LocalApprovedPalette
import com.immortal.launcher.ui.theme.PortalPrimeTheme

/**
 * Debug-only pictures of the shipped "Other alarms" rows at a chosen width and text size. The alarms are made up:
 * none is saved or armed, and the buttons do nothing. [WIDTH] is the whole panel, 32 dp padding on each side included.
 *
 *     adb -s <emulator> shell am start -S -n \
 *       com.immortal.launcher.debug/com.immortal.launcher.OtherAlarmRowPreviewActivity --ei widthDp 386 --ef fontScale 1.0
 *
 * 386 at 1.0 = the turned Mini's right column; 637 at 1.3 and 1.5 = the Portal+'s; 736 at 1.8 = the upright Mini.
 */
class OtherAlarmRowPreviewActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val width = intent.getIntExtra(WIDTH, 386).coerceIn(200, 1900)
    val fontScale = intent.getFloatExtra(FONT_SCALE, 1f).coerceIn(0.5f, 3f)
    val alarms = listOf(
        MoreAlarms.Alarm(1, AlarmConfig.Config(true, 6, 30, "Gym", AlarmDays.WEEKDAYS)),
        MoreAlarms.Alarm(2, AlarmConfig.Config(false, 22, 45, "Alarm", emptySet())),
        MoreAlarms.Alarm(3, AlarmConfig.Config(true, 7, 0, "School", AlarmDays.WEEKDAYS)),
        MoreAlarms.Alarm(4, AlarmConfig.Config(true, 10, 30, "Alarm", AlarmDays.EVERY_DAY)))
    // As with "Skip the next ring" on: 3 can be skipped, 4 is.
    val skips = mapOf(3 to AlarmSkipChoice(alarms[2], atMs = 0L, skipped = null, sunrise = null),
        4 to AlarmSkipChoice(alarms[3], atMs = null, skipped = "Skipped Wed 10:30 AM",
            sunrise = "The sunrise light still comes on at 10:10 AM, with a chime at the end"))
    setContent {
      PortalPrimeTheme {
        val density = LocalDensity.current.density
        CompositionLocalProvider(LocalApprovedPalette provides ApprovedToolsPalette,
            LocalDensity provides Density(density, fontScale)) {
          Box(Modifier.fillMaxSize().background(LocalApprovedPalette.current.background)
              .verticalScroll(rememberScrollState()).padding(16.dp)) {
            EverydayPanel("Other alarms", Modifier.width(width.dp)) {
              alarms.forEachIndexed { index, alarm ->
                if (index > 0) EverydayDivider()
                OtherAlarmRow(alarm, enabled = true, use24 = false, onChange = {}, onToggle = {}, onRemove = {},
                    skip = skips[alarm.id])
              }
            }
          }
        }
      }
    }
  }

  private companion object {
    const val WIDTH = "widthDp"
    const val FONT_SCALE = "fontScale"
  }
}
