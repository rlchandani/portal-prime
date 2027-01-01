/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallsCompactLayoutTest {
  private val portrait = LayoutClass.of(800, 1220)
  private val landscape = LayoutClass.of(1280, 740)

  @Test fun theMiniClassifiesBothWays() {
    assertEquals(LayoutClass.COMPACT_PORTRAIT, portrait)
    assertEquals(LayoutClass.COMPACT_LANDSCAPE, landscape)
  }

  @Test fun largeValuesAreThePortalPlusDesign() {
    val large = LayoutClass.LARGE
    assertEquals(CallsCompactLayout.Box(420, 280), CallsCompactLayout.selfView(large))
    assertEquals(40, CallsCompactLayout.edge(large))
    val c = CallsCompactLayout.controls(large)
    assertEquals(96, c.circle); assertEquals(134, c.column); assertEquals(150, c.endWidth); assertEquals(170, c.endColumn)
    assertEquals(36, c.bottom)
    val r = CallsCompactLayout.ring(large)
    assertEquals(260, r.outgoingAvatar); assertEquals(280, r.incomingAvatar); assertEquals(176, r.big); assertEquals(110, r.toggle)
    assertEquals(72f, r.outgoingTitle, 0f); assertEquals(84f, r.incomingTitle, 0f); assertEquals(60f, r.endedTitle, 0f)
    assertEquals(120, r.buttonsGap)
    assertEquals(260, CallsCompactLayout.remoteAvatar(large))
    assertEquals(360, CallsCompactLayout.connectionChipOffset(large))
    assertEquals(2, CallsCompactLayout.roomColumns(large))
    assertEquals(56, CallsCompactLayout.pagePadding(large))
  }

  @Test fun theUprightSelfViewIsPortraitNineBySixteen() {
    val v = CallsCompactLayout.selfView(portrait)
    assertTrue(v.heightDp > v.widthDp)
    assertEquals(9f / 16f, v.widthDp.toFloat() / v.heightDp, 0.01f)
    assertTrue(v.widthDp in 200..240)
  }

  @Test fun theTurnedSelfViewKeepsTheLandscapeShape() {
    val v = CallsCompactLayout.selfView(landscape)
    assertEquals(3f / 2f, v.widthDp.toFloat() / v.heightDp, 0.01f)
  }

  @Test fun theControlsFitTheUprightMiniComfortably() {
    val c = CallsCompactLayout.controls(portrait)
    assertTrue("width ${c.width}", c.width + 2 * 48 <= 800)
    assertTrue("touch floor", c.circle >= 64 && c.endHeight >= 64)
  }

  @Test fun theLargeControlsWouldNotHaveFit() {
    assertTrue(CallsCompactLayout.controls(LayoutClass.LARGE).width > 800 - 2 * 24)
  }

  @Test fun theTurnedLiveScreenStacksWithoutOverlapIn740() {
    val height = 740
    val edge = CallsCompactLayout.edge(landscape)
    val c = CallsCompactLayout.controls(landscape)
    val controlsTop = height - c.bottom - c.height
    val self = CallsCompactLayout.selfView(landscape)
    // Self view (under a drop-in bar of 110) ends above the controls.
    assertTrue(110 + edge + self.heightDp < controlsTop)
    // The connection chip (64 tall, offset below centre) ends above the controls.
    val chipTop = height / 2 - (CallsCompactLayout.connectionChipOffset(landscape) + 64) / 2 + CallsCompactLayout.connectionChipOffset(landscape)
    assertTrue(chipTop + 64 <= controlsTop)
    // The remote avatar ends above the chip.
    assertTrue(height / 2 + CallsCompactLayout.remoteAvatar(landscape) / 2 < chipTop)
  }

  @Test fun theTurnedRingScreenFitsIn740() {
    val r = CallsCompactLayout.ring(landscape)
    val edge = CallsCompactLayout.edge(landscape)
    // Outgoing column: live bar 72, avatar, gap, title + sub, gap, chips 64, buttons (big + label).
    val title = (r.outgoingTitle * LINE).toInt() + HEADLINE_GAP + (r.sub * LINE).toInt()
    val buttons = r.big + BIG_LABEL
    val total = 2 * edge + 72 + r.outgoingAvatar + r.gap + title + r.gap + 64 + buttons
    assertTrue("total $total", total <= 740)
    // Incoming, privacy chip on top: chips 64, avatar, gap, title + sub, buttons, gap 20, audio-only 72.
    val inTitle = (r.incomingTitle * LINE).toInt() + HEADLINE_GAP + (r.sub * LINE).toInt()
    val incoming = 2 * edge + 64 + r.incomingAvatar + r.gap + inTitle + buttons + 20 + 72
    assertTrue("incoming $incoming", incoming <= 740)
  }

  @Test fun theTurnedRingScreenStillFitsUnderTheAlarmStrip() {
    val r = CallsCompactLayout.ring(landscape, alarmRinging = true)
    val rows = 2 * CallsCompactLayout.edge(landscape) + r.gap + HEADLINE_GAP + (r.sub * LINE).toInt() + r.big + BIG_LABEL
    val outgoing = rows + 72 + r.outgoingAvatar + (r.outgoingTitle * LINE).toInt() + r.gap + 64
    val incoming = rows + 64 + r.incomingAvatar + (r.incomingTitle * LINE).toInt() + 20 + 72
    assertTrue("outgoing $outgoing", outgoing + CallsCompactLayout.ALARM_BAR <= 740)
    assertTrue("incoming $incoming", incoming + CallsCompactLayout.ALARM_BAR <= 740)
    assertEquals(CallsCompactLayout.ring(portrait), CallsCompactLayout.ring(portrait, true))
    assertEquals(CallsCompactLayout.ring(landscape), CallsCompactLayout.ring(landscape, false))
  }

  @Test fun theTurnedLiveScreenStillStacksUnderTheAlarmStrip() {
    val height = 740 - CallsCompactLayout.ALARM_BAR
    val c = CallsCompactLayout.controls(landscape)
    val controlsTop = height - c.bottom - c.height
    // Drop-in bar, then the self view.
    assertTrue(110 + CallsCompactLayout.edge(landscape) + CallsCompactLayout.selfView(landscape).heightDp < controlsTop)
    val offset = CallsCompactLayout.connectionChipOffset(landscape, alarmRinging = true)
    val chipTop = height / 2 - (offset + 64) / 2 + offset
    val avatar = CallsCompactLayout.remoteAvatar(landscape, alarmRinging = true)
    assertTrue("chip $chipTop, controls $controlsTop", chipTop + 64 <= controlsTop)
    assertTrue("avatar $avatar", height / 2 + avatar / 2 < chipTop)
    // Camera off: the avatar with its chip below, centred together.
    assertTrue(height / 2 + (avatar + 26 + 64) / 2 <= controlsTop)
  }

  @Test fun theLargeIncomingScreenStillFitsUnderTheAlarmStripWithLargeText() {
    val height = 1219 - CallsCompactLayout.ALARM_BAR
    val r = CallsCompactLayout.ring(LayoutClass.LARGE, alarmRinging = true)
    val text = 1.3f * LINE
    val column = r.incomingAvatar + 30 + (r.incomingTitle + r.sub) * text + HEADLINE_GAP + 30 + 64
    val buttonsTop = height - 56 - (r.big + 18 + 28 * text) - 30 - 72
    assertTrue("$column, $buttonsTop", (height - 200 + column) / 2 <= buttonsTop)
    assertEquals(CallsCompactLayout.ring(LayoutClass.LARGE).outgoingAvatar, r.outgoingAvatar)
  }

  /** How many lines [text] takes in [width], broken between words; each word as wide as measured at text size [at]. */
  private fun lines(text: String, width: Int, scale: Float, words: Map<String, Int>, at: Float = MEASURED_AT, space: Int = SPACE): Int {
    var lines = 1
    var used = 0f
    for (word in text.split(" ")) {
      val w = words.getValue(word) * scale / at
      assertTrue("$word is cut", w <= width)
      val next = if (used == 0f) w else used + space * scale / at + w
      if (next <= width) used = next else { lines++; used = w }
    }
    return lines
  }

  @Test fun everyLabelUnderTheButtonsIsWholeAndKeepsApartFromTheNext() {
    for (layout in listOf(portrait, landscape)) for (scale in listOf(1f, 1.05f, 1.1f, 1.15f, 1.3f)) {
      val c = CallsCompactLayout.controls(layout, scale)
      if (scale > 1f) assertTrue("a clear gap", c.column - c.labelWidth >= 12)
      for (label in LABELS) {
        val lines = lines(label, c.labelWidth - LABEL_MARGIN, scale, LABEL_WORDS, at = 1f, space = LABEL_WORD_SPACE)
        assertTrue("$layout $scale: $label takes $lines of ${c.labelLines}", lines <= c.labelLines)
      }
      assertTrue("$layout $scale: ${c.width}", c.width + 2 * CallsCompactLayout.edge(layout) <= if (layout == portrait) 800 else 1280)
      assertEquals(listOf(80, 80, 116), listOf(c.circle, c.endHeight, c.endWidth))
    }
  }

  @Test fun atNormalTextAndOnThePortalPlusTheControlsStayAsTheyWere() {
    for (layout in listOf(portrait, landscape)) for (scale in listOf(.85f, 1f)) {
      val c = CallsCompactLayout.controls(layout, scale)
      assertEquals(listOf(104, 104, 1, 688, 150), listOf(c.column, c.labelWidth, c.labelLines, c.width, c.height))
    }
    assertEquals(CallsCompactLayout.controls(LayoutClass.LARGE), CallsCompactLayout.controls(LayoutClass.LARGE, 1.3f))
  }

  @Test fun theTallerStripStillLeavesTheUprightCallItsRoom() {
    val c = CallsCompactLayout.controls(portrait, 1.3f)
    assertTrue("both lines are counted: ${c.height}", c.height >= 20 + 80 + 8 + 2 * 22 * 1.3f + 16)
    for (strip in listOf(0, CallsCompactLayout.NOTE_BAR, CallsCompactLayout.ALARM_BAR)) {
      val height = 1220 - strip
      val controlsTop = height - c.bottom - c.height
      val offset = CallsCompactLayout.connectionChipOffset(portrait, strip > 0)
      assertTrue(height / 2 - (offset + 64) / 2 + offset + 64 <= controlsTop)
      assertTrue(172 + CallsCompactLayout.edge(portrait) + CallsCompactLayout.selfView(portrait).heightDp < controlsTop)
    }
  }

  @Test fun theTurnedStripHasOneLineAndStaysBelowTheChipWithLargeText() {
    val c = CallsCompactLayout.controls(landscape, 1.3f)
    assertEquals(1, c.labelLines)
    val offset = CallsCompactLayout.connectionChipOffset(landscape)
    assertTrue(740 / 2 - (offset + 64) / 2 + offset + 64 <= 740 - c.bottom - c.height)
  }

  @Test fun nobodyCanSeeYouKeepsClearOfTheEdges() {
    val words = mapOf("Nobody" to 75, "can" to 34, "see" to 33, "you" to 34)
    val self = CallsCompactLayout.selfView(portrait)
    val room = self.widthDp - 2 * CallsCompactLayout.SHUTTER_PADDING
    assertTrue(CallsCompactLayout.SHUTTER_PADDING >= 16)
    assertEquals("as before", 1, lines(CallingCopy.NOBODY_SEES, room, 1f, words))
    assertEquals(2, lines(CallingCopy.NOBODY_SEES, room, 1.3f, words))
    // The circle, "Camera off" and both lines, centred, end above the label at the bottom.
    val column = 90 + 10 + (22 + 2 * 19) * 1.3f * LINE + 10
    assertTrue((self.heightDp + column) / 2 <= self.heightDp - 16 - 12 - 19 * 1.3f * LINE)
  }

  @Test fun theWordsOnTheOwnPictureStayInOneLine() {
    // Measured like the labels; the chip has 16 around it and 14 inside on both sides.
    val words = mapOf("You" to 37, "·" to 6, "Auto-framed" to 126, "Camera" to 76, "off" to 28)
    for (layout in listOf(portrait, landscape)) for (scale in listOf(1f, 1.05f, 1.1f, 1.15f, 1.3f)) {
      val room = CallsCompactLayout.selfView(layout).widthDp - 2 * 16 - 2 * 14
      for (text in listOf(CallsCompactLayout.selfLabel(layout, scale), CallingCopy.CAMERA_OFF))
        assertEquals("$layout $scale: $text", 1, lines(text, room, scale, words))
    }
    for (layout in LayoutClass.entries) assertEquals(CallingCopy.SELF_LABEL, CallsCompactLayout.selfLabel(layout, 1f))
    for (layout in listOf(landscape, LayoutClass.LARGE)) assertEquals(CallingCopy.SELF_LABEL, CallsCompactLayout.selfLabel(layout, 1.3f))
  }

  /** Whether the screens use these sizes can only be read from their source here; the emulator shows it. */
  @Test fun theCallScreensUseTheSizesForTheirText() {
    val folder = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.exists() }.resolve("com/immortal/launcher")
    fun source(name: String) = folder.resolve(name).readText()
    for (name in listOf("CallScreensLive.kt", "CallScreensGroupLive.kt"))
      assertTrue(name, "CallsCompactLayout.controls(layout, LocalDensity.current.fontScale)" in source(name))
    val control = source("CallScreensLive.kt").substringAfter("private fun CompactControl(").substringBefore("\n}\n")
    assertTrue("minLines = ctl.labelLines, maxLines = ctl.labelLines" in control && "Modifier.width(ctl.labelWidth.dp)" in control)
    assertTrue("CallsCompactLayout.selfLabel(layout, LocalDensity.current.fontScale)" in source("CallScreensLive.kt"))
    assertTrue("padding(horizontal = CallsCompactLayout.SHUTTER_PADDING.dp)" in source("CallingLiveKit.kt"))
  }

  @Test fun theRoomsGoOneColumnUpright() {
    assertEquals(1, CallsCompactLayout.roomColumns(portrait))
    assertEquals(2, CallsCompactLayout.roomColumns(landscape))
  }

  private companion object {
    /** A line is about 1.2× the font size. */
    const val LINE = 1.2f
    const val HEADLINE_GAP = 14
    const val BIG_LABEL = 18 + 34

    /** Every text the Mini's five columns can show. */
    val LABELS = listOf("Mute", "Unmute", "Camera on", "Camera off", "Auto frame", CallMoves.LABEL, "Volume", "Add person", "Full · 4")
    /** The words on the own picture: px from a picture of the Mini at text size 1.3, or from its letters, rounded up. */
    const val MEASURED_AT = 1.3f
    const val SPACE = 8
    /**
     * The labels: px at 18 px in Roboto Bold, rounded up. Not taken from the picture at 1.3: Android enlarges text less than
     * that, so dividing by 1.3 makes the words too narrow. Times the text size they are at least as wide as on the screen.
     */
    val LABEL_WORDS = mapOf("Mute" to 42, "Unmute" to 64, "Camera" to 63, "on" to 21, "off" to 24, "Auto" to 39, "frame" to 48,
        "To" to 20, "phone" to 51, "Volume" to 62, "Add" to 33, "person" to 56, "Full" to 30, "·" to 6, "4" to 11)
    const val LABEL_WORD_SPACE = 5
    /** Android may round each letter up. */
    const val LABEL_MARGIN = 3
  }
}
