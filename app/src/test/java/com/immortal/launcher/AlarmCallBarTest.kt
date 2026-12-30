/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A call under a ringing alarm is always named on the ring page, with its microphone and a way to end it. */
class AlarmCallBarTest {
  private val kitchen = CallContact("22222222-2222-2222-2222-222222222222", "Kitchen")
  private val live = ActiveCall("0123456789abcdef", kitchen, CallDirection.OUTGOING, CallKind.CALL, true, CallPhase.LIVE, 0L, 0L,
      cameraOn = true, covered = true)

  @Test fun theLineNamesTheCallAndTheMicrophone() {
    assertEquals("Call with Kitchen continues, microphone on", AlarmCall.line(live))
    assertEquals("Call with Kitchen continues, microphone off", AlarmCall.line(live.copy(micOn = false)))
    for (phase in listOf(CallPhase.CONNECTING, CallPhase.RECONNECTING))
      assertEquals("Call with Kitchen continues, microphone on", AlarmCall.line(live.copy(phase = phase)))
    assertEquals("Hang up", AlarmCall.button(live))
  }

  @Test fun beforeTheAnswerNoMicrophoneIsOpen() {
    val out = live.copy(phase = CallPhase.RINGING)
    assertEquals("Calling Kitchen, microphone off", AlarmCall.line(out))
    assertEquals("Cancel", AlarmCall.button(out))
    val incoming = out.copy(direction = CallDirection.INCOMING)
    assertEquals("Kitchen is calling", AlarmCall.line(incoming))
    assertEquals("Decline", AlarmCall.button(incoming))
  }

  @Test fun aCriticalAlertOverTheRingPageNamesTheMicrophoneToo() {
    assertEquals("Call with Kitchen continues, microphone on", AlarmCall.overAlert(CallState(call = live)))
    assertEquals("Call with Kitchen continues, microphone off", AlarmCall.overAlert(CallState(call = live.copy(micOn = false))))
    assertEquals(null, AlarmCall.overAlert(CallState()))
    // The alert is a plain window that no JVM test can draw, so only its text shows that it has the line.
    val takeover = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.exists() }.resolve("ControlCenterBanners.kt").readText()
        .substringAfter("private fun takeoverView(").substringBefore("private fun callLine(")
    assertTrue("addView(callLine(ctx)" in takeover)
  }

  @Test fun aGroupSaysHowManyMore() {
    val den = CallContact("33333333-3333-3333-3333-333333333333", "Den")
    val two = live.copy(legs = listOf(CallLeg(den, LegPhase.LIVE, 0L, offerer = false)))
    assertEquals("Call with Kitchen and 1 more continues, microphone on", AlarmCall.line(two))
  }

  @Test fun theMicrophoneIsNeverCutOffUprightWithLargeText() {
    val portrait = LayoutClass.of(800, 1220)
    val line = AlarmCall.line(live.copy(peer = kitchen.copy(name = "The downstairs guest bedroom Portal"), micOn = false))
    assertTrue(line, line.endsWith("continues, microphone off"))
    val button = "Hang up".length * 24f * LARGE * GLYPH + 60
    val room = 800 - 48 - 32 - 32 - button
    val text = line.length * AlarmRingLayout.barText(portrait) * LARGE * GLYPH
    assertTrue("$text in $room", text <= 2 * room * WRAPPED)
    assertTrue("two lines", 2 * AlarmRingLayout.BAR_LINE * LARGE <= AlarmRingLayout.BAR)
  }

  @Test fun dismissAndSnoozeStayOnTheScreenWithLargeText() {
    for ((layout, height) in listOf(LayoutClass.of(800, 1220) to 1220, LayoutClass.of(1280, 740) to 740)) {
      val s = AlarmRingLayout.of(layout, inCall = true)
      val header = 44 + 2 * 32 * LARGE + 1
      val body = 64 + s.clock * LINE * LARGE + 16 + s.labelLines * 30 * LINE * LARGE + s.notes * (38 * LARGE + 16) + 40 + 74
      assertTrue("$layout ${header + AlarmRingLayout.BAR + body}", header + AlarmRingLayout.BAR + body <= height)
    }
  }

  @Test fun withoutACallTheRingPageIsAsBefore() {
    for (layout in LayoutClass.entries)
      assertEquals(AlarmRingLayout.Sizes(112f, Int.MAX_VALUE, RingNotes.MAX_SHOWN), AlarmRingLayout.of(layout, inCall = false))
  }

  /** The page itself needs a Portal; this pins that the line hangs on the call alone, not on a note that expires. */
  @Test fun theRingPageShowsTheLineForAsLongAsThereIsACall() {
    val page = File("src/main/java/com/immortal/launcher/AlarmRingActivity.kt").readText()
    assertTrue("val call = if (preview) null else calls.call" in page)
    assertTrue("if (call != null) AlarmCallBar(call)" in page)
  }

  private companion object {
    const val LARGE = 1.3f
    const val LINE = 1.2f
    /** Mean glyph width and how full a wrapped line gets. */
    const val GLYPH = 0.53f
    const val WRAPPED = 0.85f
  }
}
