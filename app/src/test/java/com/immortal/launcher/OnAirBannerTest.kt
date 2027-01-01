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

/** Stop is always in reach on the on-air banner, whatever the listeners call themselves. */
class OnAirBannerTest {
  private val long = listOf("The downstairs guest bedroom Portal", "Grandmother's sewing and ironing room", "W".repeat(40))
  /** The small Portal upright and turned, and the Portal+. */
  private val widths = listOf(800f, 1280f, 1920f)

  @Test fun stopKeepsItsRoomWithThreeLongNamesAndLargeText() {
    for (width in widths) for (scale in listOf(1f, 1.3f)) for (names in listOf(long, long.take(2), long.take(1), listOf("Den"))) {
      val at = "$width at $scale, ${names.size} names"
      val w = OnAirBanner.words(names, width, scale)
      assertTrue("$at: the whole banner is on the screen", w.maxWidthDp + OnAirBanner.besideDp(scale) <= width - 32f)
      assertTrue("$at: there is room for words", w.maxWidthDp >= 300f)
      val letters = (w.who + w.rest).length * w.sp * scale * 0.53f
      assertTrue("$at: two lines hold \"${w.who}${w.rest}\"", letters <= 2 * w.maxWidthDp * 0.85f)
      assertTrue(at, w.rest.endsWith("listening to this room"))
    }
  }

  @Test fun theUsualBannerLooksAsBefore() {
    for (width in widths) assertEquals(OnAirBanner.Words("Living Area", " is listening to this room", 25f, 0f),
        OnAirBanner.words(listOf("Living Area"), width, 1f).copy(maxWidthDp = 0f))
  }

  @Test fun severalNamesAreShortened() {
    assertEquals("Den and Hall", OnAirBanner.who(listOf("Den", "Hall"), 20))
    assertEquals("Den and 2 others", OnAirBanner.who(listOf("Den", "Hall", "Attic"), 20))
    assertEquals("Den and 1 other", OnAirBanner.who(listOf("Den", "W".repeat(40)), 20))
    assertEquals("The do… and 2 others", OnAirBanner.who(long, 20))
    assertEquals("The downstairs guest…", OnAirBanner.who(long.take(1), 22))
  }

  /** The banner is a plain window no JVM test can draw: that it keeps to these numbers is read from the source. */
  @Test fun theBannerKeepsToThem() {
    val banner = listOf("src/main/java", "app/src/main/java").map { File(it, "com/immortal/launcher/IntercomOnAirOverlay.kt") }
        .first { it.exists() }.readText()
    for (line in listOf("maxWidth = dp(ctx, words.maxWidthDp); maxLines = 2; ellipsize", "COMPLEX_UNIT_SP, words.sp)",
        "COMPLEX_UNIT_SP, OnAirBanner.STOP_SP)", "COMPLEX_UNIT_SP, OnAirBanner.TIME_SP)")) assertTrue(line, line in banner)
  }

  /** Seen on an emulator on 12-31: Stop was a strip without a word, as the window was measured at a dialog's width. */
  @Test fun theWindowGetsItsWidthAsANumber() {
    val banner = listOf("src/main/java", "app/src/main/java").map { File(it, "com/immortal/launcher/IntercomOnAirOverlay.kt") }
        .first { it.exists() }.readText()
    assertTrue("WindowManager.LayoutParams(widthOf(ctx, root), WindowManager.LayoutParams.WRAP_CONTENT," in banner)
    val words = banner.substringAfter("append(words.rest)").substringBefore("val time = TextView(ctx)")
    assertTrue("only the words give way", "LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)" in words)
    assertTrue("and keeps up with the time", "refit()" in banner.substringAfter("override fun run()").substringBefore("main.postDelayed"))
  }
}
