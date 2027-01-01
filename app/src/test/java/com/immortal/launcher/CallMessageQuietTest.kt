/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** Other apps' music waits exactly while the video message page is on the screen. */
class CallMessageQuietTest {
  private val log = mutableListOf<String>()

  @Test fun musicWaitsFromStartToStopAndIsGivenBackOnce() {
    val real = LowerOthers.askToPause
    LowerOthers.askToPause = { log += "pause"; LowerOthers.Hold { log += "play" } }
    try {
      val context = Mockito.mock(Context::class.java)
      val quiet = CallMessageQuiet { LowerOthers.pausing(context) }
      quiet.pageStopped()
      assertEquals("nothing was asked for yet", emptyList<String>(), log)
      quiet.pageStarted(); quiet.pageStarted()
      assertEquals("one hold", listOf("pause"), log)
      quiet.pageStopped(); quiet.pageStopped()
      assertEquals("given back once", listOf("pause", "play"), log)
      quiet.pageStarted(); quiet.pageStopped()
      assertEquals("the page came back", listOf("pause", "play", "pause", "play"), log)
    } finally { LowerOthers.askToPause = real }
  }

  /** The page needs a running Android, so that it asks is read from the source; the emulator check covers the rest. */
  @Test fun thePageAsksAndGivesBack() {
    val source = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.exists() }.resolve("CallMessageActivity.kt").readText()
    fun body(name: String) = source.substringAfter("override fun $name(").substringBefore("\n  }\n")
    assertTrue("quiet.pageStarted()" in body("onStart"))
    assertTrue("quiet.pageStopped()" in body("onStop"))
  }
}
