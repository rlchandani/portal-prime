/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Recently played" on this Portal, covering every room: plays here are recorded when the official
 * player really starts the queue item ([MusicPlayDetector]) and broadcast as a signed
 * [MusicHistoryCodec.PLAYED] household message; other Portals' plays are merged on receipt. Kept in
 * private prefs, never sent to any server. Clear / remove apply household-wide.
 */
internal object MusicHistoryFeature {
  private const val PREFS = "music_history"
  private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }
  @Volatile private var app: Context? = null
  private val store = MusicHistoryStore(
      prefs = { checkNotNull(app).getSharedPreferences(PREFS, Context.MODE_PRIVATE) },
      send = { type, body -> HouseholdBus.send(checkNotNull(app), type, body) },
      now = System::currentTimeMillis, elapsed = SystemClock::elapsedRealtime)
  @Volatile private var installed = false
  /** Main thread only: the queue entry last recorded, so pause/resume never adds a play. */
  private var lastEntryId: Long? = null

  /** Stored history, newest first (each room's plays; [MusicHistory.listing] dedupes for display). */
  val plays: StateFlow<List<MusicPlay>> = store.plays

  fun listing(): List<MusicPlay> = MusicHistory.listing(plays.value)

  fun install(context: Context) {
    if (installed) return
    installed = true
    app = context.applicationContext
    for (type in listOf(MusicHistoryCodec.PLAYED, MusicHistoryCodec.CHANGE))
      HouseholdBus.register(type) { _, m -> store.receive(type, m.body) }
    scope.launch {
      withContext(Dispatchers.IO) { RecentPlayAllConfig.loadBefore(checkNotNull(app)) { store.load() } }
      YouTubeMusicEngine.state.collect { s -> MusicPlayDetector.started(s, lastEntryId)?.let { onStarted(it) } }
    }
  }

  /** Removes [videoId] from every Portal's history. */
  fun remove(context: Context, videoId: String) { app = context.applicationContext; store.remove(videoId) }

  /** Empties this Portal's history, and every other one's up to now (a play there after this moment stays). */
  fun clear(context: Context) { app = context.applicationContext; store.clear() }

  private fun onStarted(entry: YtQueueEntry) {
    lastEntryId = entry.id
    val track = entry.track
    store.played(MusicPlay(track.videoId, track.title, track.artist, track.thumbnailUrl, System.currentTimeMillis(),
        DinnerCall.selfName(checkNotNull(app))))
  }
}
