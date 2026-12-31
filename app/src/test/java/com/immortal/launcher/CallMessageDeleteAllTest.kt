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
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Delete all" in Settings: only a second tap, soon, on the same page and about the same messages, deletes. */
class CallMessageDeleteAllTest {
  private var shown by mutableStateOf(setOf("one"))
  private var active by mutableStateOf(true)
  private val time = CompletableDeferred<Unit>()
  private var deleted = 0
  private lateinit var ask: DeleteAsk

  private fun tap() = ask.tap { deleted++ }

  /** Arms the button, lets [meanwhile] happen and taps again. */
  private fun deletedAfter(meanwhile: () -> Unit): Int {
    HomeComposition().run({ ask = rememberDeleteAllAsk(shown, active) { time.await() } }) { settle ->
      settle()
      tap()
      settle()
      assertTrue("armed", ask.asks)
      meanwhile()
      settle()
      tap()
    }
    return deleted
  }

  @Test fun tappedAgainAtOnceItDeletesAndNoLongerAsks() {
    assertEquals(1, deletedAfter { })
    assertFalse(ask.asks)
  }

  @Test fun afterTheWaitATapOnlyAsksAgain() = assertEquals(0, deletedAfter { time.complete(Unit) })

  @Test fun aNewMessageTakesTheQuestionBack() = assertEquals(0, deletedAfter { shown = setOf("one", "two") })

  @Test fun leavingThePageTakesTheQuestionBack() = assertEquals(0, deletedAfter { active = false })

  @Test fun leavingTheAppTakesTheQuestionBack() = assertEquals(0, deletedAfter { ask.forget() })

  @Test fun aRefusalSaysWhyForAWhile() {
    var over = CompletableDeferred<Unit>()
    lateinit var refusal: DeleteAllRefusal
    HomeComposition().run({ refusal = rememberDeleteAllRefusal { over.await() } }) { settle ->
      settle()
      assertNull(refusal.text)
      for ((result, words) in listOf(DeleteAllResult.ARRIVING to "A message is arriving. Try again in a moment.",
          DeleteAllResult.CHANGED to "The messages changed. Look again first.")) {
        refusal.show(result)
        settle()
        assertEquals(words, refusal.text)
        over.complete(Unit)
        settle()
        assertNull("its time is over", refusal.text)
        over = CompletableDeferred()
      }
      refusal.show(DeleteAllResult.CHANGED)
      settle()
      refusal.show(DeleteAllResult.DONE)
      settle()
      assertNull("deleted after all", refusal.text)
    }
  }

  /** What a screen reader gets needs a real window; here only that the row asks for it. */
  @Test fun aScreenReaderHearsTheReasonAndTheWholeQuestion() {
    val block = File("src/main/java/com/immortal/launcher/CallMessageSettingsBlock.kt").readText()
    assertTrue("if (refusal != null) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier" in block)
    assertTrue("spoken = if (ask.asks) DELETE_ALL_ASK else label" in block)
  }

  /** 395 dp: "Tap again to delete all" at normal text; 482 dp at 1.3. */
  @Test fun theButtonGoesUnderATextThatWouldHaveNoRoom() {
    assertEquals("Portal+", DeleteAllPlace.BESIDE, deleteAllPlace(1_000.dp, 482.dp, 1.3f))
    assertEquals(DeleteAllPlace.BESIDE, deleteAllPlace(680.dp, 395.dp, 1f))
    assertEquals("larger letters", DeleteAllPlace.UNDER, deleteAllPlace(680.dp, 482.dp, 1.3f))
    assertEquals("322 dp column", DeleteAllPlace.UNDER_SHORT, deleteAllPlace(266.dp, 395.dp, 1f))
    assertEquals(DeleteAllPlace.UNDER_SHORT, deleteAllPlace(266.dp, 482.dp, 1.3f))
  }
}
