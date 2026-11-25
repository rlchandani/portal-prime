/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

/** Which staged personal-model file pairs the store finds on disk, in probe order, with the legacy alias honoured. */
class WakeModelStoreTest {
  @get:Rule val tmp = TemporaryFolder()

  private val context: Context = mock(Context::class.java)

  private fun wakeDir(): File = File(tmp.root, "files").also { it.mkdirs() }.let { files ->
    `when`(context.filesDir).thenReturn(files)
    `when`(context.getExternalFilesDir(WakeModelStore.DIR)).thenReturn(null)
    File(files, WakeModelStore.DIR).also { it.mkdirs() }
  }

  /** Stage a complete `<stem>.tflite` + `<stem>.json` pair; [model] false stages only the manifest (an incomplete pair). */
  private fun stage(dir: File, stem: String, model: Boolean = true) {
    if (model) File(dir, "$stem.tflite").writeText("model")
    File(dir, "$stem.json").writeText("{}")
  }

  @Test fun findsNothingWhenNoModelIsStaged() {
    wakeDir()
    assertTrue(WakeModelStore.locateAll(context, listOf("hey_jarvis", "jarvis", WakeModelStore.LEGACY_STEM)).isEmpty())
  }

  @Test fun findsEachStagedWordInProbeOrder() {
    val dir = wakeDir()
    stage(dir, "hey_jarvis")
    stage(dir, "jarvis")
    val found = WakeModelStore.locateAll(context, listOf("jarvis", "hey_jarvis", WakeModelStore.LEGACY_STEM))
    assertEquals(listOf("jarvis.tflite", "hey_jarvis.tflite"), found.map { it.model.name })
  }

  @Test fun skipsAStemWhoseManifestIsPresentButModelIsMissing() {
    val dir = wakeDir()
    stage(dir, "jarvis", model = false)
    assertTrue(WakeModelStore.locateAll(context, listOf("jarvis")).isEmpty())
  }

  @Test fun stillHonoursTheLegacyCustomAlias() {
    val dir = wakeDir()
    stage(dir, WakeModelStore.LEGACY_STEM)
    val found = WakeModelStore.locateAll(context, listOf("hey_jarvis", "jarvis", WakeModelStore.LEGACY_STEM))
    assertEquals(listOf("custom.tflite"), found.map { it.model.name })
  }
}
