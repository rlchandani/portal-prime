/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Countdown card: the nearest countdown large, the next two below when there is room. It only reads; a tap opens
 * the list with its Add form. The words change with the local day (at midnight, on return) and with the saved list,
 * and nothing runs in between. While guests are here [ImmortalWidgetContent] shows the neutral card instead.
 */
@Composable
internal fun CountdownHomeWidget(modifier: Modifier = Modifier, onEnterEdit: (() -> Unit)? = null) {
  val context = LocalContext.current
  // Null until the first read, so an unread list never says that there are no countdowns.
  var events by remember { mutableStateOf<List<CountdownConfig.Event>?>(null) }
  var resumes by remember { mutableIntStateOf(0) }
  var changes by remember { mutableIntStateOf(0) }
  OnResume { resumes++ }
  DisposableEffect(context) {
    val stop = CountdownConfig.observe(context) { changes++ }
    onDispose { stop() }
  }
  LaunchedEffect(context, resumes, changes) { events = withContext(Dispatchers.IO) { CountdownConfig.load(context) } }
  val tick by rememberWallClockDay(running = LocalApprovedLauncherPageActive.current)
  // Also on return: with the screen off no tick arrives, and the next one can be a minute away.
  val day = remember(tick, resumes) { WallClockDay.of(System.currentTimeMillis()) }
  val lines = remember(events, day) { events?.let { CountdownCard.lines(it, day) } }
  val open = { context.openApprovedHomeSettings("countdowns") }
  // The card's own click takes the hold away from the card behind it, so it passes the hold on to Customize.
  // In Customize the card is only moved and sized; an empty card has its own button.
  val opens = !lines.isNullOrEmpty() && !LocalWidgetEditing.current
  BoxWithConstraints(modifier.then(if (!opens) Modifier else Modifier.tvFocusable(RoundedCornerShape(24.dp), focusScale = 1f,
      ringColor = ApprovedHomePalette.Accent, onLongClick = onEnterEdit, onLongClickLabel = "Customize Home") { open() })) {
    val scale = HomeWidgetScale.of(maxWidth.value, maxHeight.value)
    val empty = lines?.isEmpty() == true
    ImmortalWidgetShell(title = "Countdown", openPage = "countdowns", modifier = Modifier.fillMaxSize(),
        scrollContent = empty, duplicatesBodyAction = empty) {
      when {
        lines == null -> Unit
        lines.isEmpty() -> {
          ApprovedHomeWidgetMessage("Birthdays, trips and other days to look forward to.")
          Spacer(Modifier.height(18.dp))
          ApprovedHomePillButton("Add a countdown", onClick = open)
        }
        else -> CountdownLines(lines, scale)
      }
    }
  }
}

/** [lines] is never empty. */
@Composable
private fun CountdownLines(lines: List<CountdownCardLine>, cardScale: Float) {
  val nearest = lines.firstOrNull() ?: return
  BoxWithConstraints(Modifier.fillMaxSize()) {
    // Portal firmware can under-report enlarged text in density alone; the larger of the two is always enough.
    val fontScale = maxOf(LocalDensity.current.fontScale, LocalConfiguration.current.fontScale)
    val layout = CountdownCardLayout.of(maxWidth.value, maxHeight.value, cardScale, fontScale, nearest.phrase, lines.size - 1)
    val scale = layout.scale
    Column(Modifier.fillMaxWidth()) {
      Text(nearest.name, color = ApprovedHomePalette.Text, fontSize = (CountdownCardLayout.NAME_SP * scale).sp,
          lineHeight = (CountdownCardLayout.NAME_LINE * scale).sp, fontWeight = FontWeight.Medium,
          maxLines = layout.nameLines, overflow = TextOverflow.Ellipsis)
      Text(nearest.phrase, Modifier.padding(top = (CountdownCardLayout.PHRASE_GAP * scale).dp),
          color = ApprovedHomePalette.Text, fontSize = layout.phraseSp.sp,
          lineHeight = (CountdownCardLayout.PHRASE_LINE * scale).sp, maxLines = 1, softWrap = false)
      lines.drop(1).take(layout.next).forEachIndexed { index, line ->
        val gap = if (index == 0) CountdownCardLayout.FIRST_GAP else CountdownCardLayout.NEXT_GAP
        Row(Modifier.fillMaxWidth().padding(top = (gap * scale).dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((12 * scale).dp)) {
          Text(line.name, Modifier.weight(1f), color = ApprovedHomePalette.Text, fontSize = (CountdownCardLayout.NEXT_SP * scale).sp,
              lineHeight = (CountdownCardLayout.NEXT_LINE * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(line.phrase, color = ApprovedHomePalette.Secondary, fontSize = (CountdownCardLayout.NEXT_SP * scale).sp,
              lineHeight = (CountdownCardLayout.NEXT_LINE * scale).sp, maxLines = 1, softWrap = false)
        }
      }
    }
  }
}
