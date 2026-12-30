/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A countdown being changed: turning the screen keeps the draft, and the keyboard never covers Save. */
class KeyboardCardTest {
  @Test fun turningTheScreenKeepsWhatWasTyped() {
    var upright by mutableStateOf(true)
    var draft: MutableState<String>? = null
    HomeComposition().run({
      val turning = rememberTurningContent()
      val form: @Composable () -> Unit = { draft = remember { mutableStateOf("") } }
      if (upright) key("upright") { turning(form) } else key("turned") { turning(form) }
    }) { settle ->
      settle()
      checkNotNull(draft).value = "Grandma"
      upright = false
      settle()
      assertEquals("Grandma", checkNotNull(draft).value)
    }
  }

  @Test fun whileTypingTheCardIsAsShortAsTheCustomTimer() {
    assertEquals("the Mini turned", 325, KeyboardCard.maxDp(740))
  }

  @Test fun backClosesAtOnceWhenNothingIsTyped() {
    var closed = 0
    KeyboardCard().back { closed++ }
    assertEquals(1, closed)
  }

  @Test fun bothLayoutsOfToolsAndSettingsMoveTheirContent() {
    val tools = source("ApprovedToolsHost.kt").substringAfter("private fun CompactToolWorkspace(").substringBefore("\n}\n")
    assertEquals(2, tools.split("panes { ToolsWorkspacePanes(tool.id, holder) }").size - 1)
    assertTrue("page(detail)" in source("SettingsSplitShell.kt"))
  }

  @Test fun bothCountdownFormsPinTheirButtonsAboveTheKeyboard() {
    val settings = source("CountdownSettingsActivity.kt").substringAfter("ApprovedSettingsDialog(\"Change countdown\"")
    assertTrue("ApprovedEditorsActions(\"Save\"" in settings.substringAfter("actions = {").substringBefore("CountdownFields("))
    val sheet = source("ApprovedToolsEveryday.kt").substringAfter("private fun CountdownSheet(").substringBefore("\n}\n")
    assertTrue("aboveKeyboard = true" in sheet)
  }

  private fun source(name: String): String =
      listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
          .first { it.isDirectory }.resolve(name).readText()
}
