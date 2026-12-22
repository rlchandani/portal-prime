/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Says under the switch whether this Portal can speak at all, instead of failing silently later. */
@Composable
internal fun AnnouncementVoiceStatus() {
    val context = LocalContext.current
    val scheduler = LocalSettingsComposition.current
    var voice by remember { mutableStateOf<SpeechVoice?>(null) }
    LaunchedEffect(Unit) {
        scheduler.awaitPageSettled()
        voice = withContext(Dispatchers.IO) { SpeechVoice.probe(context) }
    }
    SettingsStatusLine(voice?.summary ?: "Checking for a voice…")
}
