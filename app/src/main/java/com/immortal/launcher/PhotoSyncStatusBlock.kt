/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.immortal.launcher.photosync.PhotoSync
import com.immortal.launcher.photosync.PhotoSyncStatusText
import kotlinx.coroutines.delay

/**
 * Live photo-sharing status under the Sharing switches: whether this Portal is in sync, how many
 * photos it holds, when it last checked, which Portals it is sharing with and when each was last
 * heard from, and the schedule. Shown only while sharing is on.
 */
@Composable
internal fun PhotoSyncStatusBlock() {
  val status by PhotoSync.status.collectAsState()
  if (!status.enabled) return
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) { now = System.currentTimeMillis(); delay(TICK_MS) }
  }
  Column {
    Card {
      SyncInfoRow("Status", PhotoSyncStatusText.headline(status))
      Divider()
      SyncInfoRow("Shared album here", PhotoSyncStatusText.photos(status))
      Divider()
      SyncInfoRow("Last checked", PhotoSyncStatusText.ago(status.lastCheckAt, now))
      status.peers.forEach { peer ->
        Divider()
        SyncInfoRow(peer.name.ifBlank { peer.host }, "Seen ${PhotoSyncStatusText.ago(peer.seenAt, now)}")
      }
    }
    FooterNote(PhotoSyncStatusText.footer(status))
  }
}

private const val TICK_MS = 15_000L
