/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a settings slider shows between a drag and the answer to its save. */
class SettingsSliderDraftTest {
  private val draft = SettingsSliderDraft()

  @Test fun aRefusedLevelGivesTheSavedOneBack() {
    draft.drag(80)
    assertEquals(80, draft.lift(saved = 50))
    assertEquals("until the save answers", 80, draft.shown(50))
    draft.settle(enabled = true)
    assertEquals(50, draft.shown(50))
  }

  @Test fun aBackgroundSaveKeepsTheChosenLevelUntilItAnswers() {
    draft.drag(80); draft.lift(saved = 50)
    draft.settle(enabled = false)
    assertEquals(80, draft.shown(50))
    draft.settle(enabled = true)
    assertEquals("saved", 80, draft.shown(80))
    assertEquals("refused", 50, draft.shown(50))
  }

  @Test fun aLevelChangedElsewhereNeverMovesTheThumbUnderAFinger() {
    draft.drag(80)
    draft.settle(enabled = true)
    assertEquals(80, draft.shown(20))
    assertEquals(80, draft.lift(saved = 20))
    draft.drag(70)
    draft.settle(enabled = true)
    assertEquals("a new drag before the answer", 70, draft.shown(80))
  }

  @Test fun theSavedLevelIsNotSavedAgain() {
    assertNull("a tap that moved nothing", draft.lift(saved = 50))
    draft.drag(80); draft.drag(50)
    assertNull(draft.lift(saved = 50))
    assertEquals(20, draft.shown(20))
  }

  @Test fun aRowTurnedOffUnderAFingerDropsTheDrag() {
    draft.drag(80)
    draft.settle(enabled = false)
    assertEquals(50, draft.shown(50))
  }
}
