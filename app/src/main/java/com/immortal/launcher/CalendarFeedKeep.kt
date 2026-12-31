/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Gives [CalendarFeed] its files on this Portal, and removes the file of a calendar that is removed or replaced. */
internal object CalendarFeedKeep {
  private const val TAG = "ImmortalCalendarFeed"
  internal const val FOLDER = "calendar_feeds"
  internal const val SHARED_KEY = "calendar_url"

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val sharedChanges = MutableStateFlow(0)
  @Volatile private var disk: CalendarFeedDisk? = null
  /** Held here: SharedPreferences keeps listeners weakly. */
  private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

  /** Before the first calendar is read. Touches no file. */
  fun install(context: Context) {
    if (disk != null) return
    val app = context.applicationContext
    disk = CalendarFeedDisk({ File(ProcessCacheDir.of(app), FOLDER) }, { inUse(app) }, { Log.w(TAG, it) })
        .also { CalendarFeed.keepOn(it) }
  }

  /** Once per process; safe to call again. */
  @Synchronized fun watch(context: Context) {
    if (listener != null) return
    listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == null || key == SHARED_KEY) sharedChanges.update { it + 1 }
    }.also { processPrefs(context, ScreensaverConfig.PREFS).registerOnSharedPreferenceChangeListener(it) }
    scope.launch { onAddressChange(sharedChanges, WhosThereStore.loaded, WhosThereStore.householdState, ::tidy) }
  }

  /** Blocking. */
  fun tidy() {
    disk?.tidy()
  }

  /** As saved, so guest mode, which only hides the calendar, removes nothing. */
  private fun inUse(app: Context): CalendarAddresses {
    // First: people read after this are complete when it says so.
    val complete = WhosThereStore.loaded.value
    val own = WhosThereStore.householdState.value.people.mapNotNull { it.calendarUrl }
    return CalendarAddresses(listOfNotNull(ScreensaverConfig.load(app).calendarUrl) + own, complete)
  }
}

/** Calls [changed] now and whenever the shared calendar ([shared] counts), a person's own or whether people are [loaded] changes. */
internal suspend fun onAddressChange(
    shared: Flow<Int>, loaded: Flow<Boolean>, household: Flow<WhosThereHousehold>, changed: () -> Unit,
) = combine(shared, loaded, household) { count, known, people -> Triple(count, known, people.people.mapNotNull { it.calendarUrl }) }
    .distinctUntilChanged().collect { changed() }
