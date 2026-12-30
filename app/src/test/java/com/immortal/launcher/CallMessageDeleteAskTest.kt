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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Tap to delete" must not wait for ever: minutes later one touch would delete. That [rememberTapAgain] itself goes back is
 * tested in [CallsRecentDayTest]; the two screens need a real window, so here only that they ask through it.
 */
class CallMessageDeleteAskTest {
  @Test fun bothMessageScreensAskOnlyForAWhile() {
    val asking = Regex("""var (\w+) by rememberTapAgain\(""")
    val label = Regex("""if \((\w+)\) (?:"Tap to delete"|TAP_TO_DELETE) else "Delete"""")
    val found = File("src/main/java/com/immortal/launcher").listFiles { f -> f.name.startsWith("CallMessage") }!!
        .mapNotNull { f -> f.readText().let { text -> label.find(text)?.let { Triple(f.name, it.groupValues[1], asking.find(text)?.groupValues?.get(1)) } } }
        .sortedBy { it.first }
    assertEquals(listOf(Triple("CallMessageListScreen.kt", "confirm", "confirm"),
        Triple("CallMessagePlayScreen.kt", "confirmDelete", "confirmDelete")), found)
  }

  /** Shrinking when the question times out would put "Call" where the finger is. */
  @Test fun onceAskedDeleteNeverShrinksAgain() {
    for (layout in LayoutClass.values()) assertTrue("$layout", deleteKeepsAskWidth(asked = true, layout = layout))
  }

  @Test fun beforeTheFirstTapOnlyTheUprightMiniIsWider() {
    assertFalse(deleteKeepsAskWidth(asked = false, layout = LayoutClass.LARGE))
    assertFalse(deleteKeepsAskWidth(asked = false, layout = LayoutClass.COMPACT_LANDSCAPE))
    assertTrue(deleteKeepsAskWidth(asked = false, layout = LayoutClass.COMPACT_PORTRAIT))
  }
}
