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
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.filterNotNull

/** Longer than any app name; a pasted page of text is cut here. */
internal const val APPS_SEARCH_WORD_MAX = 64

/** [typed] as Apps may search for it: one line, no control characters, bounded; null when nothing is left. */
internal fun appsSearchWord(typed: String): String? =
    typed.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        .take(APPS_SEARCH_WORD_MAX).dropLastWhile { it.isHighSurrogate() }.trimEnd()
        .ifEmpty { null }

/** Carries the word typed in Home's search to the Apps page, which takes it once, whenever it is composed. */
internal class AppsSearchHandoff {
  private var waiting by mutableStateOf<String?>(null)

  fun offer(typed: String) { waiting = appsSearchWord(typed) }

  suspend fun collect(open: (String) -> Unit) = snapshotFlow { waiting }.filterNotNull().collect { word ->
    waiting = null
    open(word)
  }
}
