/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.theme.LocalApprovedPalette

private const val HALF_DAY = 12
private const val DAY = 24

/**
 * An alarm's hour as typed. [pm] says how to read [text]: null = 0–23, otherwise 1–12 in that half of the day. So the
 * draft means the same hour even if the clock setting changes while its sheet is open. Pure.
 */
internal data class AlarmHourDraft(val text: String, val pm: Boolean? = null) {
  /** The hour to save, 0–23; null while [text] is unfinished or not on the clock. 12 AM = 0, 12 PM = 12. */
  fun hour(): Int? {
    if (pm == null) return ApprovedToolsEverydayValidation.number(text, 0, DAY - 1)
    return ApprovedToolsEverydayValidation.number(text, 1, HALF_DAY)?.let { inHalf(it, pm) }
  }

  /** The same hour as the household's clock writes it. A text that is no hour is emptied, never read another way. */
  fun shownIn(use24: Boolean): AlarmHourDraft {
    if (use24 == (pm == null)) return this
    val hour = hour()
    return when {
      hour == null -> AlarmHourDraft("", if (use24) null else false)
      use24 -> of(hour)
      else -> AlarmHourDraft((if (hour % HALF_DAY == 0) HALF_DAY else hour % HALF_DAY).toString(), hour >= HALF_DAY)
    }
  }

  fun typed(text: String) = copy(text = text)

  /** AM or PM tapped; the number stays. A 24-hour draft has no halves. */
  fun half(pm: Boolean) = if (this.pm == null) this else copy(pm = pm)

  /** One hour on or back, round the whole day: 11 AM, 12 PM, 1 PM. Without a valid hour it starts at [fallback]. */
  fun stepped(increase: Boolean, fallback: Int): AlarmHourDraft {
    if (pm == null) return copy(text = ApprovedToolsEverydayValidation.stepNumber(
        text, fallback, 0, DAY - 1, increase = increase, wrap = true))
    val from = hour() ?: inHalf(fallback, pm)
    return of((from + (if (increase) 1 else DAY - 1)) % DAY).shownIn(false)
  }

  companion object {
    fun of(hour: Int) = AlarmHourDraft(hour.toString())

    private fun inHalf(hour: Int, pm: Boolean): Int = hour % HALF_DAY + (if (pm) HALF_DAY else 0)
  }
}

/** Two columns need their − and + with the range between them; a narrower place puts Minute below Hour. */
internal fun alarmTimeFieldsBeside(widthDp: Float, fontScale: Float): Boolean = widthDp >= 280f + 148f * fontScale

/** Hour and Minute of an alarm sheet. [onHour] applies one edit to the current hour draft. */
@Composable
internal fun AlarmTimeFields(
    hour: AlarmHourDraft, minute: String, use24: Boolean, enabled: Boolean,
    fallbackHour: Int, fallbackMinute: Int,
    onHour: ((AlarmHourDraft) -> AlarmHourDraft) -> Unit, onMinute: (String) -> Unit,
) {
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    if (alarmTimeFieldsBeside(maxWidth.value, LocalDensity.current.fontScale)) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f)) { AlarmHourField(hour, use24, fallbackHour, enabled, onHour) }
        Column(Modifier.weight(1f)) { AlarmMinuteField(minute, fallbackMinute, enabled, onMinute) }
      }
    } else {
      Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.fillMaxWidth()) { AlarmHourField(hour, use24, fallbackHour, enabled, onHour) }
        Column(Modifier.fillMaxWidth()) { AlarmMinuteField(minute, fallbackMinute, enabled, onMinute) }
      }
    }
  }
}

@Composable
private fun AlarmHourField(draft: AlarmHourDraft, use24: Boolean, fallback: Int, enabled: Boolean,
    onEdit: ((AlarmHourDraft) -> AlarmHourDraft) -> Unit) {
  val shown = draft.shownIn(use24)
  EverydayNumberField("Hour", shown.text, if (use24) 0 else 1, if (use24) DAY - 1 else HALF_DAY, fallback,
      enabled = enabled,
      onStep = { increase -> onEdit { it.shownIn(use24).stepped(increase, fallback) } },
      below = {
        if (!use24) HalfDayChips(pm = shown.pm == true, enabled = enabled) { pm -> onEdit { it.shownIn(false).half(pm) } }
      }) { text -> onEdit { it.shownIn(use24).typed(text) } }
}

/** Exact minute offsets remain editable without rounding or a second sheet. */
@Composable
private fun AlarmMinuteField(minute: String, fallback: Int, enabled: Boolean, onChange: (String) -> Unit) {
  EverydayNumberField("Minute", minute, 0, 59, fallback, wrap = true, enabled = enabled, onChange = onChange)
}

/** AM and PM, one of them chosen; they look like the day chips below them. */
@Composable
private fun HalfDayChips(pm: Boolean, enabled: Boolean, onSelect: (Boolean) -> Unit) {
  val palette = LocalApprovedPalette.current
  val chosenInk = if (palette.dark) palette.background else Color.White
  Row(Modifier.fillMaxWidth().padding(top = 16.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    listOf(false to "AM", true to "PM").forEach { (half, label) ->
      val chosen = half == pm
      Surface(
          selected = chosen,
          onClick = { onSelect(half) },
          enabled = enabled,
          shape = RoundedCornerShape(16.dp),
          color = if (chosen) palette.accent else palette.surface2,
          contentColor = if (chosen) chosenInk else palette.text,
          modifier = Modifier.weight(1f).heightIn(min = 68.dp),
          border = BorderStroke(1.dp, palette.divider),
      ) {
        Text(
            label, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
            fontSize = 24.sp, textAlign = TextAlign.Center, maxLines = 1,
            modifier = Modifier.padding(vertical = 16.dp))
      }
    }
  }
}
