/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The optional name in Home's custom timer dialog. */
class HomeTimerNameTest {
  private val max = DinnerWire.MAX_NAME
  private val house = "\uD83C\uDFE0"

  @Test fun aBlankNameStartsTheDefaultTimer() {
    listOf("", "   ", "\t").forEach { assertEquals(SharedTimer.DEFAULT_NAME, HomeTimerName.toStart(it)) }
    assertEquals("Pasta", HomeTimerName.toStart("Pasta"))
  }

  @Test fun typingStopsAtTheSameCapAsTools() {
    assertEquals("", HomeTimerName.typed(""))
    assertEquals("Pasta ", HomeTimerName.typed("Pasta "))
    assertEquals("x".repeat(max), HomeTimerName.typed("x".repeat(max)))
    assertEquals("x".repeat(max), HomeTimerName.typed("x".repeat(max + 25)))
  }

  @Test fun theCapNeverLeavesHalfACharacter() {
    assertEquals("an emoji that just fits stays", "x".repeat(max - 2) + house, HomeTimerName.typed("x".repeat(max - 2) + house))
    assertEquals("one that does not goes whole", "x".repeat(max - 1), HomeTimerName.typed("x".repeat(max - 1) + house))
    assertEquals("a letter keeps its accent or goes", "x".repeat(max - 1), HomeTimerName.typed("x".repeat(max - 1) + "e\u0301"))
    assertFalse(HomeTimerName.typed("x" + house.repeat(max)).last().isHighSurrogate())
  }

  @Test fun theNameReachesAnotherPortalAsItWouldFromTools() {
    val self = "11111111-1111-1111-1111-111111111111"
    fun arrives(sent: String): String {
      val timer = SharedTimerOps.create("a1b2c3d4e5f6", DinnerWire.cleanName(sent) ?: SharedTimer.DEFAULT_NAME,
          "Kitchen", self, 600_000L, 1_000_000L, self)!!
      return SharedTimerWire.decode(SharedTimerWire.encode(timer, 1_000_000L), 5_000_000L)!!.name
    }
    for (text in listOf("Pasta", "  Pasta  ", "", "   ", "Kids’ bath $house", "x".repeat(max + 5))) {
      val fromTools = text.take(max).ifBlank { SharedTimer.DEFAULT_NAME }
      assertEquals("\"$text\"", arrives(fromTools), arrives(HomeTimerName.toStart(HomeTimerName.typed(text))))
    }
  }

  /** Both ways into the dialog: the widget and its "Timers" page. */
  @Test fun bothHomeTimerStartsSendTheTypedName() {
    val text = source("SharedTimersHome.kt")
    val dialogs = Regex("""CustomTimerDialog\(""").findAll(text).count()
    val forwarded = Regex("""CustomTimerDialog\(onStart = \{ name, ms ->[^}]*sharedTimerStart\(context, name, ms\)""").findAll(text).count()
    assertEquals(2, dialogs)
    assertEquals("a dialog that drops the name", dialogs, forwarded)
  }

  /** Somebody who only wants the minutes never sees the keyboard. */
  @Test fun noHomeDialogAsksForFocusByItself() {
    val text = source("HomeDialogs.kt")
    listOf("requestFocus", "FocusRequester", "SoftwareKeyboardController").forEach { assertFalse(it, text.contains(it)) }
  }

  /** Nothing moves the card for the keyboard on a Portal (hidden status bar), so typing itself has to. */
  @Test fun theCardGoesToTheTopWhileTheNameIsTyped() {
    val text = source("HomeDialogs.kt")
    assertEquals(1, Regex("""atTop = endTyping != null""").findAll(text).count())
    assertEquals(1, Regex("""HomeDialogPlace\(atTop\)""").findAll(text).count())
  }

  private fun source(name: String): String =
      File(listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }, name).readText()
}
