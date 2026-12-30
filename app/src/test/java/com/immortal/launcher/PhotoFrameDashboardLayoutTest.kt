/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.text.format.DateFormat
import android.view.View
import android.view.ViewPropertyAnimator
import android.widget.TextView
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The ambient dashboard's arrangement per window class, and the shipped line gaps it now applies. */
class PhotoFrameDashboardLayoutTest {
  @Test fun portalPlusKeepsItsCentredColumnAndSizes() {
    val a = PhotoFrameDashboard.layoutFor(LayoutClass.LARGE)
    assertTrue(a.centred); assertFalse(a.columns); assertFalse(a.compact)
    assertEquals(120f, a.clockSp, 0f); assertEquals(28f, a.dateSp, 0f)
    assertEquals(0, a.sideDp); assertEquals(0, a.quoteMaxDp)
    // The gaps the card always meant to have (they never applied before the fix).
    assertEquals(listOf(18, 10, 14), PhotoFrameDashboard.LINE_GAPS_DP)
  }

  @Test fun miniUprightIsALeftColumnWithABoundedQuote() {
    val a = PhotoFrameDashboard.layoutFor(LayoutClass.COMPACT_PORTRAIT)
    assertFalse(a.centred); assertFalse(a.columns)
    assertEquals(56, a.sideDp); assertEquals(168f, a.clockSp, 0f); assertEquals(560, a.quoteMaxDp)
    assertEquals(48, a.infoTopDp)
  }

  @Test fun theNextLineKeepsOnlyTheTimeOfAPrivateEvent() {
    assertEquals("Next: 9:00 AM · Private", PhotoFrameDashboard.nextLine("9:00 AM", "🔒 Surprise"))
    assertEquals("Next: 9:00 AM · Dentist", PhotoFrameDashboard.nextLine("9:00 AM", "Dentist"))
  }

  /** The real card coming up: what it writes for a private device event. */
  @Test fun theCardItselfNeverWritesAPrivateTitle() {
    val work = ArrayList<Runnable>()
    val event = CalendarEvent(1L, "Private: surprise", 1_794_899_100_000L, 1_794_902_700_000L, false, "Town hall")
    val card = PhotoFrameDashboard(PrefsPortal().context, Mockito.mock(PhotoFrameViews::class.java), io = { Executor { work += it } },
        post = { r, delay -> if (delay == 0L) r.run() }, enabled = { true }, nightPhoto = { false }, nextEvent = { event })
    fun set(name: String, value: Any) =
        PhotoFrameDashboard::class.java.getDeclaredField(name).apply { isAccessible = true }.set(card, value)
    val line = Mockito.mock(TextView::class.java)
    listOf("dashClock", "dashDate", "dashWeather", "dashAlmanac").forEach { set(it, Mockito.mock(TextView::class.java)) }
    set("dashEvent", line)
    set("laidOut", LayoutClass.LARGE)
    val animator = Mockito.mock(ViewPropertyAnimator::class.java, Mockito.RETURNS_SELF)
    set("panel", Mockito.mock(View::class.java).also { Mockito.`when`(it.animate()).thenReturn(animator) })
    Mockito.mockStatic(DateFormat::class.java).use { formats ->
      formats.`when`<String> { DateFormat.getBestDateTimePattern(Mockito.any(), Mockito.anyString()) }.thenReturn("EEEE, MMMM d") // the real one: DateFormatter keeps it for this thread
      card.cycle.run()
      work.last().run() // the event's read; the one before it is the almanac's
    }
    val written = Mockito.mockingDetails(line).invocations.filter { it.method.name == "setText" }.map { it.arguments[0].toString() }
    assertEquals(1, written.size)
    assertTrue(written.single(), written.single().startsWith("Next: ") && written.single().endsWith(" · Private"))
  }

  @Test fun miniTurnedIsTwoColumns() {
    val a = PhotoFrameDashboard.layoutFor(LayoutClass.COMPACT_LANDSCAPE)
    assertTrue(a.columns); assertFalse(a.centred)
    assertEquals(72, a.sideDp); assertEquals(56, a.columnGapDp); assertEquals(150f, a.clockSp, 0f)
  }
}
