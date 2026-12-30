/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * What is typed for one setting while its editor is open. A value saved meanwhile by the phone, another Portal or a
 * script neither replaces it nor is overwritten by a field nobody touched.
 */
@Stable
internal class SettingDraft(private val opened: String) {
  var text by mutableStateOf(opened)

  enum class Save { KEEP_STORED, APPLY, INVALID }

  fun save(valid: (String) -> Boolean): Save = when {
    untouched(text, opened) -> Save.KEEP_STORED
    valid(text) -> Save.APPLY
    else -> Save.INVALID
  }

  companion object {
    fun untouched(typed: String, opened: String): Boolean = typed.trim() == opened.trim()

    /** A number or time saved as it was when the editor [opened], though it was changed elsewhere meanwhile. */
    fun wouldUndo(chosen: Int, opened: Int, stored: Int): Boolean = chosen == opened && stored != opened
  }
}

/** Starts from [value] each time the editor opens. A [secret] starts empty and is never shown; left empty it is kept. */
@Composable
internal fun rememberSettingDraft(open: Boolean, value: String, secret: Boolean): SettingDraft =
    remember(open) { SettingDraft(if (secret) "" else value) }
