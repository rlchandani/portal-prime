/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An install outlives the Store screen that started it. */
class StoreInstallStateTest {
  private val start = StoreInstallState<String>()

  @Test fun aPromptThatArrivesWithTheStoreClosedIsStillThereWhenItOpens() {
    val s = start.progress("vlc", StoreInstallState.DOWNLOADING).closed()
    assertEquals(StoreInstallState.DOWNLOADING, s.status["vlc"])
    val waiting = s.needsConfirm("vlc", "prompt").closed()
    assertEquals("prompt", waiting.confirms["vlc"]?.prompt)
    assertTrue(StoreInstallState.busy(waiting.status["vlc"]))
  }

  @Test fun twoPromptsAreBothKeptAndEachHasItsOwnId() {
    val s = start.needsConfirm("a", "one").needsConfirm("b", "two").needsConfirm("a", "again")
    assertEquals(setOf("a", "b"), s.confirms.keys)
    assertEquals(3, s.confirms.getValue("a").id.toInt())
    assertEquals(2, s.confirms.getValue("b").id.toInt())
  }

  @Test fun everyEndingDropsThePromptAndFreesTheButton() {
    val waiting = start.needsConfirm("a", "prompt")
    for (done in listOf(waiting.succeeded("a"), waiting.ended("a", "Installation cancelled"))) {
      assertNull(done.confirms["a"])
      assertFalse(StoreInstallState.busy(done.status["a"]))
    }
  }

  @Test fun closingTheStoreClearsShownResultsAndAPromptNobodyCanShow() {
    assertTrue(start.ended("a", "Install failed").succeeded("b").closed().status.isEmpty())
    assertTrue(start.needsConfirm("a", null).closed().status.isEmpty())
  }

  @Test fun aDaemonInstallCountsAsInstalledEachTime() {
    val s = start.progress("a", StoreInstallState.INSTALLED).progress("a", StoreInstallState.INSTALLED)
    assertEquals(2, s.installed["a"])
  }
}
