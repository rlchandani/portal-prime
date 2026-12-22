/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Settings › Night: says why the screen won't go off, when it can't. Nothing when all is well. */
@Composable
internal fun NightNotesContent() {
    val context = LocalContext.current.applicationContext
    val resume = rememberApprovedResume()
    val saved by rememberScreensaverEditor().settings
    val admin by produceState(true, resume) { value = withContext(Dispatchers.IO) { ScreenControl.isAdminActive(context) } }
    Column { nightNotes(saved, admin).forEach { FooterNote(it) } }
}

/** Pure. */
internal fun nightNotes(settings: ScreensaverConfig.Settings, screenOffAllowed: Boolean): List<String> = buildList {
    if (SleepScheduler.runsOvernight(settings) && settings.overnightStartMin == settings.overnightEndMin)
        add("Overnight starts and ends at the same time, so it never runs.")
    if (!screenOffAllowed) add("Hearthpane isn't allowed to turn this Portal's screen off yet. Set it up in Settings › Device.")
}
