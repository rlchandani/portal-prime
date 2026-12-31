/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Tap to delete" must not wait for ever: minutes later one touch would delete. And once it has asked, the button keeps its
 * width, or "Watch" and "Call" would slide to where the finger is.
 */
class CallMessageDeleteAskTest {
  private var message by mutableStateOf("one")
  private var time = CompletableDeferred<Unit>()
  private var deleted = 0
  private lateinit var ask: DeleteAsk

  private fun screen(test: suspend (suspend () -> Unit) -> Unit) =
      HomeComposition().run({ ask = rememberDeleteAsk(message) { time.await() } }) { settle -> settle(); test(settle) }

  private fun tap() = ask.tap { deleted++ }

  @Test fun theFirstTapAsksAndTheSecondDeletes() = screen { settle ->
    tap()
    settle()
    assertEquals(true to 0, ask.asks to deleted)
    tap()
    assertEquals(1, deleted)
  }

  @Test fun whenTheTimeIsOverItAsksAnewButKeepsItsWidth() = screen { settle ->
    tap()
    settle()
    time.complete(Unit)
    settle()
    assertFalse("the time is over", ask.asks)
    assertEquals(TAP_TO_DELETE, ask.roomFor(LayoutClass.LARGE))
    assertEquals(TAP_TO_DELETE, ask.roomFor(LayoutClass.COMPACT_LANDSCAPE))
    time = CompletableDeferred()
    tap()
    assertEquals("asks again first", 0, deleted)
  }

  /** After a delete the next message is there at once, with the finger still on the button. */
  @Test fun theNextMessageIsNotAskedAboutAndNothingMoves() = screen { settle ->
    tap()
    settle()
    message = "two"
    settle()
    assertFalse(ask.asks)
    assertEquals(TAP_TO_DELETE, ask.roomFor(LayoutClass.LARGE))
  }

  @Test fun beforeTheFirstTapOnlyTheUprightMiniKeepsRoom() = screen {
    assertNull(ask.roomFor(LayoutClass.LARGE))
    assertNull(ask.roomFor(LayoutClass.COMPACT_LANDSCAPE))
    assertEquals(TAP_TO_DELETE, ask.roomFor(LayoutClass.COMPACT_PORTRAIT))
  }

  /** These need a real window, so only that they use it: both screens the shared button, and that button the room. */
  @Test fun bothMessageScreensUseTheSharedButton() {
    for (name in listOf("CallMessageListScreen.kt", "CallMessagePlayScreen.kt")) {
      val text = source(name)
      assertTrue(name, "rememberDeleteAsk(" in text && "CallDeletePill(ask," in text)
      assertFalse("$name has a Delete of its own", "\"Delete\"" in text)
    }
    assertTrue("roomFor = ask.roomFor(currentLayoutClass())" in source("CallDeletePill.kt"))
    assertTrue("modifier.then(room)" in source("CallingKit.kt"))
  }

  /** Asking a phone with a short name to hand the call back must not pull "Done" under the finger. */
  @Test fun moveItBackKeepsItsWidthWhileItAsks() {
    val button = source("CallScreensMove.kt").substringAfter("if (canPull) CallPill(").substringBefore("CallPill(\"Done\"")
    assertTrue(button, "\"Asking " in button && "roomFor = CallingCopy.MOVE_BACK" in button)
    assertTrue("a long name gives way, not Done", "Modifier.weight(1f, fill = false)" in button)
  }

  private fun source(name: String) = File("src/main/java/com/immortal/launcher/$name").readText()
}
