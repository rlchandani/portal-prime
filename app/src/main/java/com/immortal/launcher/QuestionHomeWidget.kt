/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume

/**
 * The Question of the day card: a tap shows the answer, another hides it, here only. The question comes from the app
 * itself and changes with the local day; nothing is fetched, saved or counted. It names nobody, so guests see it too.
 */
@Composable
internal fun QuestionHomeWidget(modifier: Modifier = Modifier, onEnterEdit: (() -> Unit)? = null) {
  var openedOn by remember { mutableStateOf<Long?>(null) }
  var resumes by remember { mutableIntStateOf(0) }
  OnResume { resumes++ }
  val tick by rememberWallClockDay(running = LocalApprovedLauncherPageActive.current)
  // Also on return: with the screen off no tick arrives, and the next one can be a minute away.
  val day = remember(tick, resumes) { WallClockDay.of(System.currentTimeMillis()).index }
  // The card's own click takes the hold away from the card behind it, so it passes the hold on to Customize.
  // In Customize the card is only moved and sized.
  BoxWithConstraints(modifier.then(if (LocalWidgetEditing.current) Modifier else Modifier.tvFocusable(RoundedCornerShape(24.dp),
      focusScale = 1f, ringColor = ApprovedHomePalette.Accent, onLongClick = onEnterEdit,
      onLongClickLabel = "Customize Home") { openedOn = QuestionCard.tapped(openedOn, day) })) {
    val scale = HomeWidgetScale.of(maxWidth.value, maxHeight.value)
    Column(Modifier.fillMaxSize().padding(30.dp)) {
      // Nothing to set, so no Settings button; the short title fits the narrow column.
      ApprovedHomeWidgetHeading("Today’s question", "bulb", action = null) {}
      Spacer(Modifier.height(22.dp))
      QuestionAndAnswer(DailyContent.triviaOn(day), QuestionCard.isOpen(openedOn, day), scale, Modifier.weight(1f).fillMaxWidth())
    }
  }
}

@Composable
private fun QuestionAndAnswer(trivia: DailyContent.Trivia, open: Boolean, cardScale: Float, modifier: Modifier) {
  BoxWithConstraints(modifier) {
    // Portal firmware can under-report enlarged text in density alone; the larger of the two is always enough.
    val fontScale = maxOf(LocalDensity.current.fontScale, LocalConfiguration.current.fontScale)
    val scale = QuestionCardLayout.of(maxWidth.value, maxHeight.value, cardScale, fontScale, trivia).scale
    Column(Modifier.fillMaxWidth()) {
      Text(trivia.question, color = ApprovedHomePalette.Text, fontSize = (QuestionCardLayout.QUESTION_SP * scale).sp,
          lineHeight = (QuestionCardLayout.QUESTION_LINE * scale).sp, fontWeight = FontWeight.Medium)
      Spacer(Modifier.height((QuestionCardLayout.GAP * scale).dp))
      if (open) Text(trivia.answer, color = ApprovedHomePalette.Accent, fontSize = (QuestionCardLayout.ANSWER_SP * scale).sp,
          lineHeight = (QuestionCardLayout.ANSWER_LINE * scale).sp, fontWeight = FontWeight.SemiBold)
      else Text(QuestionCard.HINT, color = ApprovedHomePalette.Secondary, fontSize = (QuestionCardLayout.HINT_SP * scale).sp,
          lineHeight = (QuestionCardLayout.HINT_LINE * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}
