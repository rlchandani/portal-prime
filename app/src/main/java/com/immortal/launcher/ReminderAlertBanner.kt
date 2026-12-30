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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Home overlay for a due reminder ([ReminderAlerts]): "Reminder · for Maya — Call Dr. Rao's clinic".
 * A private one reads "A private reminder for Maya" unless Maya is here alone. Done ticks it off
 * everywhere (offered only when the title shows); Dismiss hides it on this Portal. Switched on ([ReminderLaterConfig]),
 * "In 10 min" and "In an hour" move it for the whole household, also only when the title shows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReminderAlertBanner(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val alert by ReminderAlerts.alert.collectAsState()
  val a = alert ?: return
  val state by ReminderStore.state.collectAsState()
  val ui by WhosThere.state.collectAsState()
  val r = a.moment.reminderIn(state) ?: return
  val showTitle = ReminderAlerts.showsTitle(r, ui)
  val owner = ReminderVisibility.ownerLabel(r, ui.people)
  val clock = rememberReminderScreenClock(state)
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  val enter = remember(a.moment) { Animatable(0f) }
  LaunchedEffect(a.moment) { enter.animateTo(1f, tween(ReminderBannerState.APPEAR_MS)) }
  var banner by remember(a.moment) { mutableStateOf(ReminderBannerState()) }
  // Its own clock: with animations switched off the banner is there at once, and a second tap still isn't meant for it.
  LaunchedEffect(a.moment) { delay(ReminderBannerState.APPEAR_MS.toLong()); banner = banner.copy(ready = true) }
  val laterOn by rememberPreferenceSnapshot(ReminderLaterConfig.PREFS) { ReminderLaterConfig.load(it).enabled }
  val choices = ReminderLater.offered(laterOn, showTitle)
  val actions: @Composable () -> Unit = {
    if (showTitle) ApprovedHomePillButton("Done") {
      banner.tap {
        scope.launch {
          val result = withContext(Dispatchers.IO) { ReminderAlerts.markDone(context, a) }
          banner = banner.answered(result)
        }
      }
    }
    choices.forEach { choice ->
      ApprovedHomePillButton(choice.label) {
        banner.tap {
          scope.launch {
            val result = withContext(Dispatchers.IO) { ReminderAlerts.later(context, a, choice) }
            banner = banner.answered(result)
          }
        }
      }
    }
    ApprovedHomeTextButton("Dismiss") { banner.tap { ReminderAlerts.dismiss(a) } }
  }
  ApprovedHomeSurface(modifier.padding(bottom = 120.dp).widthIn(max = 980.dp)
      .graphicsLayer { alpha = enter.value; translationY = (1f - enter.value) * 40f }, radius = 36.dp) {
    Column(Modifier.padding(horizontal = 32.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Box(Modifier.size(72.dp).clip(RoundedCornerShape(36.dp)).background(ApprovedHomePalette.Chrome),
            contentAlignment = Alignment.Center) {
          if (showTitle || r.household) ApprovedHomeIcon("bell", Modifier.size(36.dp), ApprovedHomePalette.Accent)
          else WhosThereGlyph(WtGlyph.LOCK, ApprovedHomePalette.Accent, 34.dp)
        }
        Column(Modifier.weight(1f, fill = false)) {
          val time = ReminderDue.bannerTime(r, clock.nowMs, clock.zone, clock.use24)
          Text(listOfNotNull("Reminder", if (r.household) null else "for $owner", time).joinToString(" · "),
              color = ApprovedHomePalette.Secondary, fontSize = 22.sp, lineHeight = 30.sp, maxLines = 1)
          Text(if (showTitle) r.title else "A private reminder for $owner", color = ApprovedHomePalette.Text,
              fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
          if (banner.failed && showTitle) Text("Couldn’t save that. Try again.", color = ApprovedHomePalette.Text,
              fontSize = 22.sp, lineHeight = 30.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (choices.isEmpty()) actions()
      }
      // Four don't fit beside the text, not even on the widest banner; on a narrow one they wrap.
      if (choices.isNotEmpty()) FlowRow(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
          verticalArrangement = Arrangement.spacedBy(12.dp)) { actions() }
    }
  }
}
