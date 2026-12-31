/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.immortal.launcher.ui.theme.LocalAdvancedSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Open this tool once", for Home's Tools tab. The request lives in memory and is used up by the first Tools page that
 * comes to the front, so turning the Portal, coming back to Home or a restart never opens the tool again.
 */
internal object ToolsOpenRequest {
  private val pending = MutableStateFlow<String?>(null)
  val asked: StateFlow<String?> = pending.asStateFlow()
  /** The tool that is speaking or recording right now ([ToolsVoiceInUse]). */
  @Volatile private var voiceIn: String? = null

  fun ask(id: String) { pending.value = id }

  @Synchronized
  fun take(): String? = pending.value.also { pending.value = null }

  fun voice(id: String, on: Boolean) {
    if (on) voiceIn = id else if (voiceIn == id) voiceIn = null
  }

  /** The [open] tool has a timer going, or is speaking or recording: nobody is taken away from it. */
  fun inUse(open: String?, timers: List<SharedTimer>): Boolean = when (open) {
    null -> false
    "timers" -> timers.any { it.state.live }
    else -> open == voiceIn
  }

  /** What Tools shows after a request for [id]; null leaves it on [open]. */
  fun target(id: String, open: String?, inUse: Boolean, hidden: Boolean, advanced: Boolean): String? =
      id.takeIf { it != open && !inUse && !hidden && ApprovedToolsCatalog.resolve(it, advanced) != null }
}

/** Goes to the Tools tab and opens the tool [id] there, if nothing speaks against it. */
internal fun android.content.Context.openTool(id: String) {
  ToolsOpenRequest.ask(id)
  if (!openApprovedHomeTab(ApprovedLauncherTab.TOOLS)) ToolsOpenRequest.take()
}

/** Only Home's Tools tab answers ([enabled]), and only while it is in front: it is composed ahead, hidden. */
@Composable
internal fun OpenAskedTool(enabled: Boolean, open: String?, onOpen: (String) -> Unit) {
  val front = enabled && LocalApprovedLauncherPageActive.current
  val advanced = LocalAdvancedSettings.current
  val asked by ToolsOpenRequest.asked.collectAsState()
  LaunchedEffect(front, asked) {
    if (!front) return@LaunchedEffect
    val id = ToolsOpenRequest.take() ?: return@LaunchedEffect
    ToolsOpenRequest.target(id, open, ToolsOpenRequest.inUse(open, SharedTimers.timers.value),
        GuestPolicy.hidesTool(id), advanced)?.let(onOpen)
  }
}

/** Marks the tool [id] as speaking or recording while [on]. */
@Composable
internal fun ToolsVoiceInUse(id: String, on: Boolean) {
  DisposableEffect(id, on) {
    ToolsOpenRequest.voice(id, on)
    onDispose { ToolsOpenRequest.voice(id, false) }
  }
}
