/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The settings index, asked for off the main thread: the first time it still has to be built, and built while drawing
 * it held up the search dialog's first frame.
 */
internal suspend fun loadHomeSettingsIndex(
    build: () -> List<ApprovedSettingsSearchResult> = ::approvedSettingsSearchIndex,
): List<ApprovedSettingsSearchResult> = withContext(Dispatchers.Default) { build() }

/**
 * The index for one opening of Home's search; null until it is ready. Each opening asks [load] again; the index itself
 * is kept by [approvedSettingsSearchIndex].
 */
@Composable
internal fun rememberHomeSettingsIndex(
    load: suspend () -> List<ApprovedSettingsSearchResult> = { loadHomeSettingsIndex() },
): State<List<ApprovedSettingsSearchResult>?> =
    produceState<List<ApprovedSettingsSearchResult>?>(null) { value = load() }

/** Settings matching [query]; null (not "none") while there is no [index] to look in. */
internal fun homeSettingsResults(
    index: List<ApprovedSettingsSearchResult>?,
    query: String,
): List<ApprovedSettingsSearchResult>? = index?.let { approvedSettingsSearch(it, query) }
