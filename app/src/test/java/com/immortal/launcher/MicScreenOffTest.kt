/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class MicScreenOffTest {
  private val context = Mockito.mock(Context::class.java)
  private val receivers = mutableListOf<BroadcastReceiver>()
  private var ended = 0
  private var inUse = true
  private val mic = MicScreenOff(context, { inUse }) { ended++ }

  init {
    Mockito.doAnswer { receivers += it.getArgument<BroadcastReceiver>(0); null }.`when`(context)
        .registerReceiver(Mockito.any(BroadcastReceiver::class.java), Mockito.any(IntentFilter::class.java))
    Mockito.doAnswer { receivers -= it.getArgument<BroadcastReceiver>(0); null }.`when`(context)
        .unregisterReceiver(Mockito.any(BroadcastReceiver::class.java))
  }

  private fun send(action: String?, to: BroadcastReceiver = receivers.single()) =
      to.onReceive(context, Mockito.mock(Intent::class.java).also { Mockito.doReturn(action).`when`(it).action })

  @Test fun theScreenGoingOffEndsIt() {
    mic.start()
    send(Intent.ACTION_SCREEN_OFF)
    assertEquals(1, ended)
  }

  @Test fun theScreenComingOnDoesNot() {
    mic.start()
    send(Intent.ACTION_SCREEN_ON)
    send(null)
    assertEquals(0, ended)
  }

  /** The page composes a frame after the tap; the screen can go off before that. */
  @Test fun aMicrophoneOpenedJustNowCountsAndAClosedOneDoesNot() {
    inUse = false
    mic.start()
    send(Intent.ACTION_SCREEN_OFF)
    mic.left()
    assertEquals(0, ended)
    inUse = true
    send(Intent.ACTION_SCREEN_OFF)
    assertEquals(1, ended)
    mic.left()
    assertEquals(2, ended)
  }

  @Test fun itListensOnceAndOnlyWhileThePageIsThere() {
    assertTrue(receivers.isEmpty())
    mic.start(); mic.start()
    val only = receivers.single()
    mic.stop(); mic.stop()
    assertTrue(receivers.isEmpty())
    send(Intent.ACTION_SCREEN_OFF, to = only) // was already on its way
    assertEquals(0, ended)
  }

  @Test fun everyScreenOffCountsAlsoOnALitScreen() {
    assertTrue(CallScreenOff.endsMicrophone(Intent.ACTION_SCREEN_OFF))
    for (action in listOf(Intent.ACTION_SCREEN_ON, null)) assertFalse("$action", CallScreenOff.endsMicrophone(action))
  }

  /** No Compose on the JVM: that every page with a microphone asks is read from the source. */
  @Test fun everyPageThatRecordsAsks() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }
    fun body(file: String, name: String) = root.resolve(file).readText().substringAfter("fun $name(").substringBefore("\n}\n")
    for ((file, page) in listOf("ApprovedToolsAudio.kt" to "ToolsNotesContent", "ApprovedToolsAudio.kt" to "ToolsIntercomContent",
        "IntercomActivity.kt" to "IntercomContent", "jarvis/wake/capture/WakeCaptureActivity.kt" to "VoiceSession",
        "jarvis/wake/capture/WakeCaptureActivity.kt" to "TrainingClipsSession"))
      assertTrue(page, "MicEndsUnseen(" in body(file, page))
  }
}
