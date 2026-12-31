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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is typed in Settings stays when the same setting is changed elsewhere. */
class SettingDraftTest {
  private var open by mutableStateOf(false)
  private var stored by mutableStateOf("old")
  private lateinit var draft: SettingDraft

  private fun editor(secret: Boolean = false, test: suspend (suspend () -> Unit) -> Unit) =
      HomeComposition().run({ draft = rememberSettingDraft(open, stored, secret) }, test)

  @Test fun aChangeFromOutsideLeavesTheTypedText() = editor { settle ->
    open = true
    settle()
    assertEquals("old", draft.text)
    draft.text = "half typed"
    stored = "from the phone"
    settle()
    assertEquals("half typed", draft.text)
    assertEquals(SettingDraft.Save.APPLY, draft.save { true })
  }

  @Test fun anUntouchedFieldDoesNotOverwriteTheNewerValue() = editor { settle ->
    open = true
    settle()
    stored = "from the phone"
    settle()
    assertEquals(SettingDraft.Save.KEEP_STORED, draft.save { true })
    draft.text = " old "
    assertEquals("spaces are no edit", SettingDraft.Save.KEEP_STORED, draft.save { true })
  }

  @Test fun theNextOpeningShowsWhatIsStoredThen() = editor { settle ->
    open = true
    settle()
    draft.text = "cancelled"
    open = false
    stored = "from the phone"
    settle()
    open = true
    settle()
    assertEquals("from the phone", draft.text)
  }

  @Test fun aPasswordStartsEmptyAndIsNeverShown() = editor(secret = true) { settle ->
    open = true
    settle()
    assertEquals("", draft.text)
    assertEquals("left empty it is kept", SettingDraft.Save.KEEP_STORED, draft.save { true })
    draft.text = "half typed"
    stored = "from the phone"
    settle()
    assertEquals("half typed", draft.text)
    open = false
    settle()
    open = true
    settle()
    assertEquals("", draft.text)
  }

  @Test fun onlyAnEditIsChecked() {
    val draft = SettingDraft("old")
    assertEquals(SettingDraft.Save.KEEP_STORED, draft.save { false })
    draft.text = ""
    assertEquals("clearing is an edit", SettingDraft.Save.APPLY, draft.save { it.isEmpty() })
    assertEquals(SettingDraft.Save.INVALID, draft.save { false })
  }

  @Test fun anUntouchedNumberOrTimeDoesNotUndoANewerOne() {
    assertTrue(SettingDraft.wouldUndo(chosen = 10, opened = 10, stored = 25))
    assertFalse("chosen here", SettingDraft.wouldUndo(chosen = 15, opened = 10, stored = 25))
    assertFalse("nothing changed: saving works as before", SettingDraft.wouldUndo(chosen = 10, opened = 10, stored = 10))
  }
}
