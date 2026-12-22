/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.io.File
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** A Context whose preference files are separate in-memory stores: one Portal's storage for config tests. */
/** With [dir], its private folders exist too, so a file on disk can disagree with what was loaded. */
internal class PrefsPortal(dir: File? = null) {
  private val files = HashMap<String, ScreensaverTestPrefs>()

  val context: Context = mock(Context::class.java).also { c ->
    `when`(c.applicationContext).thenReturn(c)
    `when`(c.getSharedPreferences(anyString(), anyInt())).thenAnswer { prefs(it.getArgument(0)) }
    if (dir != null) {
      `when`(c.dataDir).thenReturn(dir)
      `when`(c.noBackupFilesDir).thenReturn(File(dir, "no_backup"))
    }
  }

  fun prefs(name: String): ScreensaverTestPrefs = files.getOrPut(name) { ScreensaverTestPrefs() }
}
