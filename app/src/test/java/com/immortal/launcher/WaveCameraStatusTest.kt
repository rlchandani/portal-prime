/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Wave for next photo" needs the camera; without access its row says so. */
class WaveCameraStatusTest {
  @Test fun theRowSaysWhenTheCameraIsNotAllowedAndWhereToAllowIt() {
    assertNull(waveCameraLine(cameraAllowed = true))
    val line = waveCameraLine(cameraAllowed = false)!!
    assertTrue(line, "waving does nothing" in line)
    val page = SettingsTree.pages.single { it.id == SettingsPageIds.SYSTEM }
    assertTrue(line, "${page.title} › App permissions" in line)
    assertEquals(1, SettingsPageSections.of(page.id).flatMap { it.items }.filterIsInstance<SettingsExternalItem>()
        .count { it.title == "App permissions" })
  }

  @Test fun theLineBelongsToTheWaveRow() {
    val source = File("src/main/java/com/immortal/launcher/SettingsLiveStatus.kt").readText()
    assertTrue("\"screensaver.gestureWave\" -> waveStatus()" in source)
  }
}
