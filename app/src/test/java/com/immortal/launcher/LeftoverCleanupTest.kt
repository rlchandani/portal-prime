/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito

/** What the cleaning after each start does, by the call the app makes. */
class LeftoverCleanupTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test fun theLinksInAnOldFileOfFacesGo() {
    val context = PrefsPortal(temporary.root).context
    Mockito.`when`(context.filesDir).thenReturn(temporary.root)
    Mockito.`when`(context.cacheDir).thenReturn(temporary.newFolder("cache"))
    val file = temporary.root.resolve("face_focus.json")
    file.writeText(JSONObject().put("https://photos.test/a.jpg?key=secret", "").put("file:///b.jpg", "").toString())
    Mockito.mockStatic(Log::class.java).use { LeftoverCleanup.run(context) }
    val stored = file.readText()
    assertFalse(stored, "https" in stored || "secret" in stored)
    assertEquals(2, JSONObject(stored).length())
    assertTrue(JSONObject(stored).has("file:///b.jpg"))
  }
}
