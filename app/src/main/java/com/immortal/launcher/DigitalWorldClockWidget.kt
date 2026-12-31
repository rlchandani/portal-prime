/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume
import java.util.Date
import java.util.TimeZone

/**
 * The Digital world clock: the same clocks and names as [ImmortalWorldClockWidget], as a grid of large digital times
 * with "Tomorrow" or "Yesterday" where it is another day. [DigitalWorldClockLayout] sizes everything from the slot.
 * It redraws once a minute, on the wall clock's own tick, and not at all while its page is hidden.
 */
@Composable
internal fun DigitalWorldClockWidget(modifier: Modifier = Modifier) {
  val clocks by rememberWorldClocks()
  val times = rememberZoneTimes(remember(clocks) { clocks.take(WorldClocks.ON_WIDGET).map { it.zone } })
  val use24 = rememberUse24OnHome()
  val now by rememberWallClockMinute(running = LocalApprovedLauncherPageActive.current)
  ImmortalWidgetShell(title = "Digital clocks", openPage = "world", modifier = modifier, scrollContent = false) {
    if (clocks.isEmpty()) ApprovedHomeWidgetMessage("Add cities to see their local time.")
    else if (times != null) BoxWithConstraints(Modifier.fillMaxSize()) {
      // Portal firmware can under-report enlarged text in density alone; the larger of the two is always enough.
      val fontScale = maxOf(LocalDensity.current.fontScale, LocalConfiguration.current.fontScale)
      val lines = rememberDigitalClockLines(clocks)
      val layout = DigitalWorldClockLayout.of(maxWidth.value, maxHeight.value, clocks.size, fontScale, lines)
      DigitalWorldClockGrid(clocks, layout, lines.day, now, times, use24, maxWidth)
    }
  }
}

/** The lines' real heights in this font; the day's is never less than its letters need. */
@Composable
private fun rememberDigitalClockLines(clocks: List<WorldClock>): DigitalClockLines {
  val measurer = rememberTextMeasurer()
  val style = LocalTextStyle.current
  val density = LocalDensity.current
  return remember(clocks, measurer, style, density) {
    // Measured large, so that whole pixels hardly count.
    fun height(text: String, sp: Float, line: Float?, weight: FontWeight? = null): Float {
      val lineHeight = line?.let { (it * MEASURE_SCALE).sp } ?: TextUnit.Unspecified
      val sized = style.merge(TextStyle(fontSize = (sp * MEASURE_SCALE).sp, fontWeight = weight)).copy(lineHeight = lineHeight)
      return measurer.measure(text, sized, softWrap = false, maxLines = 1).size.height / with(density) { MEASURE_SCALE.sp.toPx() }
    }
    DigitalClockLines(
        time = height(WIDEST_TIME, TIME_SP, DigitalWorldClockLayout.TIME_LINE),
        name = clocks.maxOf { height(it.label, NAME_SP, DigitalWorldClockLayout.NAME_LINE, FontWeight.Medium) },
        day = maxOf(DigitalWorldClockLayout.DAY_LINE, height(DAY_LETTERS, DAY_SP, DigitalWorldClockLayout.DAY_LINE), height(DAY_LETTERS, DAY_SP, null)))
  }
}

/** The household's clocks, followed live: they can be changed from the phone while Home is open. */
@Composable
internal fun rememberWorldClocks(): State<List<WorldClock>> =
    rememberPreferenceSnapshot(ImmortalSettings.PREFS) { WorldClocks.load(it) }

/** The time format, followed live, with Android's own 12/24-hour setting (used on Automatic) read again on resume. */
@Composable
internal fun rememberUse24OnHome(): Boolean {
  val context = LocalContext.current
  val format by rememberPreferenceSnapshot(ImmortalSettings.PREFS) { ImmortalSettings.load(it).clockFormat }
  var system24 by remember { mutableStateOf(DateFormat.is24HourFormat(context)) }
  OnResume { system24 = DateFormat.is24HourFormat(context) }
  return ImmortalSettings.resolve24Hour(format, system24)
}

@Composable
private fun DigitalWorldClockGrid(clocks: List<WorldClock>, layout: DigitalWorldClockLayout, dayLine: Float, now: Date,
    times: ZoneTimes, use24: Boolean, width: Dp) {
  val locale = LocalConfiguration.current.locales[0]
  val gap = DigitalWorldClockLayout.GAP_DP.dp
  val shown = clocks.take(layout.shown)
  // The Portal's own zone is read with each tick, so a changed zone shows by the next minute.
  val faces = remember(shown, now, times, use24, locale) {
    shown.map { digitalClockFace(now, it, times.at(it.zone, now), TimeZone.getDefault(), use24, locale) }
  }
  Column(Modifier.fillMaxSize()) {
    if (faces.isNotEmpty()) Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
      val cell = (width - gap * (layout.columns - 1)) / layout.columns
      faces.chunked(layout.columns).forEach { line ->
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
          line.forEach { DigitalClockCell(it, layout.scale, layout.showDay, dayLine, cell, Modifier.width(cell).fillMaxHeight()) }
        }
      }
    } else Spacer(Modifier.weight(1f))
    val hidden = clocks.size - faces.size
    if (hidden > 0) Text(if (faces.isEmpty()) "$hidden ${if (hidden == 1) "clock" else "clocks"}" else "$hidden more",
        color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = DigitalWorldClockLayout.FOOTER_LINE.sp, maxLines = 1)
  }
}

/** One clock: the time with a small AM/PM, its name, and the day there. */
@Composable
private fun DigitalClockCell(face: DigitalClockFace, scale: Float, showDay: Boolean, dayLine: Float, width: Dp, modifier: Modifier) {
  val name = rememberDigitalNameFit(face.name, scale, showDay, width)
  val timeScale = rememberDigitalTimeScale(face, scale, width)
  Column(modifier.ccSpeak(face.spoken), verticalArrangement = Arrangement.Center) {
    Row {
      Text(face.time, Modifier.alignByBaseline(), color = ApprovedHomePalette.Text, fontSize = (TIME_SP * scale * timeScale).sp,
          lineHeight = (DigitalWorldClockLayout.TIME_LINE * scale).sp, letterSpacing = (-1).sp, maxLines = 1, softWrap = false)
      if (face.marker.isNotEmpty()) Text(face.marker, Modifier.alignByBaseline().padding(start = (MARKER_GAP_DP * scale).dp),
          color = ApprovedHomePalette.Secondary, fontSize = (MARKER_SP * scale * timeScale).sp,
          lineHeight = (DigitalWorldClockLayout.NAME_LINE * scale).sp, maxLines = 1, softWrap = false)
    }
    val nameLine = if (name.lines == 1) DigitalWorldClockLayout.NAME_LINE else TWO_LINE_NAME * name.scale
    Text(face.name, Modifier.padding(top = (DigitalWorldClockLayout.NAME_GAP * scale).dp), color = ApprovedHomePalette.Text,
        fontSize = (NAME_SP * scale * name.scale).sp, lineHeight = (nameLine * scale).sp, fontWeight = FontWeight.Medium,
        maxLines = name.lines, softWrap = name.lines > 1)
    // A name on two lines takes the day's line.
    if (showDay && name.lines == 1) Text(face.day, color = ApprovedHomePalette.Secondary, fontSize = (DAY_SP * scale).sp,
        lineHeight = (dayLine * scale).sp, maxLines = 1, softWrap = false)
  }
}

@Composable
private fun rememberDigitalNameFit(name: String, scale: Float, showDay: Boolean, width: Dp): WorldClockNameFit {
  val measurer = rememberTextMeasurer()
  val style = LocalTextStyle.current
  val density = LocalDensity.current
  return remember(name, scale, showDay, width, measurer, style, density) {
    val available = with(density) { width.toPx() }
    fun styled(s: Float) = style.merge(TextStyle(fontSize = (NAME_SP * scale * s).sp, fontWeight = FontWeight.Medium))
    val oneLine = measurer.measure(name, styled(1f), softWrap = false, maxLines = 1).size.width.toFloat()
    // Two lines of 28 at .9 or less fit the name and day lines together (54); a word is never split across them.
    worldClockNameFit(available, oneLine, if (!showDay) null else { s ->
      val words = name.split(' ')
      s <= TWO_LINE_MAX && words.all { measurer.measure(it, styled(s), softWrap = false, maxLines = 1).size.width <= available } &&
          measurer.measure(name, styled(s), constraints = Constraints(maxWidth = available.toInt())).lineCount <= 2
    })
  }
}

/** Under 1 only where a language's AM/PM is too long for the cell; the same all day, so the time never jumps in size. */
@Composable
private fun rememberDigitalTimeScale(face: DigitalClockFace, scale: Float, width: Dp): Float {
  val measurer = rememberTextMeasurer()
  val style = LocalTextStyle.current
  val density = LocalDensity.current
  return remember(face.marker, scale, width, measurer, style, density) {
    fun measured(text: String, sp: Float) =
        measurer.measure(text, style.merge(TextStyle(fontSize = (sp * scale).sp)), softWrap = false, maxLines = 1).size.width
    val marker = if (face.marker.isEmpty()) 0f
        else measured(face.marker, MARKER_SP) + with(density) { (MARKER_GAP_DP * scale).dp.toPx() }
    worldClockNameFit(with(density) { width.toPx() }, measured(WIDEST_TIME, TIME_SP) + marker).scale
  }
}

private const val WIDEST_TIME = "00:00"
private const val DAY_LETTERS = "Today"
private const val MEASURE_SCALE = 4f
private const val TIME_SP = 48f
private const val MARKER_SP = 22f
private const val MARKER_GAP_DP = 6f
private const val NAME_SP = 22f
private const val DAY_SP = 20f
private const val TWO_LINE_NAME = 28f
private const val TWO_LINE_MAX = .9f
