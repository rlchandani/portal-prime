/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.platform.LocalInputModeManager
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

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

  /** A card with a field being typed in, whose focus goes when it is cleared. */
  private fun typing() = KeyboardCard().also { card ->
    val manager = Mockito.mock(FocusManager::class.java)
    Mockito.doAnswer { card.focused(hasFocus = false, touch = true); null }.`when`(manager).clearFocus(Mockito.anyBoolean())
    card.focus = manager
    card.focused(hasFocus = true, touch = true)
    assertTrue(card.typing)
  }

  @Test fun backThatHidesTheKeyboardBringsTheWholeCardBackAndTheNextOneCloses() {
    var closed = 0
    val card = typing()
    assertTrue("the press", card.backBeforeKeyboard(released = false))
    assertTrue("still typing until the release", card.typing)
    assertTrue("the release", card.backBeforeKeyboard(released = true))
    assertFalse(card.typing)
    assertFalse("left to the dialog", card.backBeforeKeyboard(released = false))
    card.back { closed++ }
    assertEquals(1, closed)
  }

  /** What the modifier around the fields does with a key that is on its way to the keyboard. */
  private fun keyFilter(card: KeyboardCard): (KeyEvent) -> Boolean {
    var modifier: Modifier = Modifier
    HomeComposition().run({
      CompositionLocalProvider(LocalInputModeManager provides Mockito.mock(InputModeManager::class.java)) {
        modifier = card.watching()
      }
    }) { settle -> settle() }
    val filters = modifier.foldIn(emptyList<Any?>()) { found, element ->
      found + (element as? InspectableValue)?.takeIf { "Keyboard" in element.javaClass.simpleName }
          ?.inspectableElements?.map { it.value }?.toList().orEmpty()
    }.filterIsInstance<Function1<*, *>>()
    @Suppress("UNCHECKED_CAST")
    return filters.single() as (KeyEvent) -> Boolean
  }

  private fun keyEvent(code: Int, action: Int): KeyEvent {
    val native = Mockito.mock(android.view.KeyEvent::class.java)
    Mockito.`when`(native.keyCode).thenReturn(code)
    Mockito.`when`(native.action).thenReturn(action)
    return KeyEvent(native)
  }

  @Test fun onlyBackIsTakenFromTheKeyboardAndItsReleaseEndsTheTyping() {
    val card = typing()
    val takes = keyFilter(card)
    val (down, up) = android.view.KeyEvent.ACTION_DOWN to android.view.KeyEvent.ACTION_UP
    assertFalse("a letter is typed", takes(keyEvent(android.view.KeyEvent.KEYCODE_A, up)))
    assertTrue("the press", takes(keyEvent(android.view.KeyEvent.KEYCODE_BACK, down)))
    assertTrue("still typing until the release", card.typing)
    assertTrue("the release", takes(keyEvent(android.view.KeyEvent.KEYCODE_BACK, up)))
    assertFalse(card.typing)
    assertFalse("left to the dialog", takes(keyEvent(android.view.KeyEvent.KEYCODE_BACK, down)))
  }

  @Test fun aRemoteOnAFieldIsNoTyping() {
    val card = typing()
    card.focused(hasFocus = true, touch = false)
    assertFalse(card.typing)
    assertFalse(card.backBeforeKeyboard(released = true))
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
