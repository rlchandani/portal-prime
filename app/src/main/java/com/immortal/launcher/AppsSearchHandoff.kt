/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.filterNotNull

/** Longer than any app name; a pasted page of text is cut here. */
internal const val APPS_SEARCH_WORD_MAX = 64

/** [typed] as Apps may search for it: one line, no control characters, bounded; empty when nothing is left. */
internal fun appsSearchWord(typed: String): String =
    typed.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        .take(APPS_SEARCH_WORD_MAX).dropLastWhile { it.isHighSurrogate() }.trimEnd()

/**
 * Carries the word typed in Home's search to the Apps page, which takes it once, whenever it is composed. An empty
 * word is handed over too: Apps then opens unfiltered.
 */
internal class AppsSearchHandoff {
  /** Offered and not taken yet; a page composed for it starts filtered. */
  var waiting by mutableStateOf<String?>(null)
    private set

  fun offer(typed: String) { waiting = appsSearchWord(typed) }

  suspend fun collect(open: (String) -> Unit) = snapshotFlow { waiting }.filterNotNull().collect { word ->
    waiting = null
    open(word)
  }
}

/** Who is in front of Apps: a word typed for one audience is not for the next. */
internal data class AppsAudience(val home: WhosThereHomeView, val guests: Boolean)

@Composable
internal fun rememberAppsAudience(): AppsAudience {
  val home by WhosThere.homeView.collectAsState()
  val guests by GuestMode.state.collectAsState() // Guest mode counts even where Who's there? is not running
  return AppsAudience(home, guests.active && GuestMode.isOn())
}

/** The search on the Apps page, which is retained while other pages show. [waiting] is a word already offered. */
internal class AppsSearch(audience: AppsAudience, open: Boolean, waiting: String?) {
  private var audience by mutableStateOf(audience)
  private var handedOver by mutableStateOf(!waiting.isNullOrEmpty())
  var query by mutableStateOf(waiting.orEmpty())
    private set
  var open by mutableStateOf(open || !waiting.isNullOrEmpty())
    private set

  fun type(text: String) { query = text }

  fun show() { open = true }

  fun close() { open = false; query = ""; handedOver = false }

  fun toggle() { if (open) close() else show() }

  /** A word from Home; an empty one shows every app. */
  fun hand(word: String) {
    close()
    if (word.isEmpty()) return
    query = word
    open = true
    handedOver = true
  }

  /** The page is no longer in front: a word from Home was for that visit. One typed here stays, as before. */
  fun leave() { if (handedOver) close() }

  /** Called while composing, before [query] is read, so no frame shows the word to the next [now]. */
  fun showFor(now: AppsAudience) {
    if (now == audience) return
    audience = now
    if (handedOver) close() else query = ""
  }
}
