/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A dialog or list item is composed once more after its data is gone, so it must not insist on that data. */
class LeavingContentSourceTest {
  private fun source(name: String) = File("src/main/java/com/immortal/launcher/$name").readText()

  @Test fun renamingAFolderSurvivesTheFolderClosing() {
    val dialog = source("AppSwitcherActivity.kt").substringAfter("AppsDialog(\"Rename folder\"").substringBefore("OutlinedTextField(")
    assertTrue("the folder's name is read before the dialog", "val current: String = renamed" in dialog)
    assertFalse("folder!!" in dialog)
  }

  @Test fun editingAFolderSurvivesTheFolderClosing() {
    val dialog = source("AppSwitcherActivity.kt").substringAfter("AppsDialog(\"Edit folder contents\"").substringBefore("ApprovedAppsButton(\"Done\"")
    assertTrue("the folder's name is read before the dialog", "val current: String = edited" in dialog)
    assertFalse("folder!!" in dialog)
  }

  @Test fun theFileErrorSurvivesTryAgain() {
    assertFalse("error!!" in source("ApkBrowserActivity.kt"))
  }
}
