/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Trace
import android.util.Log
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalContext
import com.immortal.launcher.settings.MusicSettings
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** A settings page that is open shows a phone's change at once. */
class LiveSettingsTest {
  private object NoNodes : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index: Int, instance: Unit) = Unit
    override fun insertBottomUp(index: Int, instance: Unit) = Unit
    override fun remove(index: Int, count: Int) = Unit
    override fun move(from: Int, to: Int, count: Int) = Unit
    override fun onClear() = Unit
  }

  @Test fun aPhonesChangeShowsOnTheOpenPage() = Mockito.mockStatic(Trace::class.java).use {
    Mockito.mockStatic(Log::class.java).use { runBlocking { openPage() } }
  }

  private suspend fun openPage() {
    val prefs = ScreensaverTestPrefs()
    val context = Mockito.mock(Context::class.java)
    `when`(context.applicationContext).thenReturn(context)
    `when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(prefs)
    val before = MusicNightConfig.load(context).quietCap
    var shown: Boolean? = null
    val frames = BroadcastFrameClock()
    withContext(frames) {
      val recomposer = Recomposer(coroutineContext)
      val runner = launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
      val composition = Composition(NoNodes, recomposer)
      suspend fun settle() = repeat(20) {
        Snapshot.sendApplyNotifications(); yield(); frames.sendFrame(0L); yield()
      }
      try {
        composition.setContent {
          CompositionLocalProvider(LocalContext provides context) {
            val settings by rememberLiveSettings(MusicSettings.domain)
            shown = settings.quietCap
          }
        }
        settle()
        assertEquals(before, shown)
        MusicSettings.domain.applyFromRemote(context, JSONObject().put("quietCap", !before))
        settle()
        assertEquals(!before, shown)
      } finally {
        composition.dispose(); recomposer.cancel(); runner.cancel()
      }
    }
  }

  /** These drew the snapshot they opened with until they were opened again. */
  @Test fun theEditorsWithTheirOwnSnapshotStayLive() {
    fun source(name: String) = File("src/main/java/com/immortal/launcher/$name").readText()
    listOf("MusicSettingsPage.kt" to "rememberLiveSettings(MusicSettings.domain)",
        "MusicSettingsContent.kt" to "rememberLiveSettings(FollowMeSettings.domain)",
        "SleepSettingsActivity.kt" to "rememberLiveSettings(SettingsDomains.screensaver)",
        "GuestSetupScreen.kt" to "ReloadOnDomainChanges(",
        "AlmanacSettingsContent.kt" to "CalendarPacks.observeSnapshot(").forEach { (file, live) ->
      assertTrue(file, live in source(file))
    }
  }

  @Test fun aNumberBeingEnteredIsNotReplaced() {
    val dialog = File("src/main/java/com/immortal/launcher/SettingsRenderer.kt").readText()
        .substringAfter("fun <S> ApprovedIntDialog(").substringBefore("ApprovedSettingsDialog(")
    assertTrue("var draft by remember { mutableStateOf(value.toString()) }" in dialog)
  }
}
