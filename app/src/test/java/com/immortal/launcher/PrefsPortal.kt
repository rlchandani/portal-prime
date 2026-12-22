/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** A Context whose preference files are separate in-memory stores: one Portal's storage for config tests. */
internal class PrefsPortal {
  private val files = HashMap<String, ScreensaverTestPrefs>()

  val context: Context = mock(Context::class.java).also { c ->
    `when`(c.applicationContext).thenReturn(c)
    `when`(c.getSharedPreferences(anyString(), anyInt())).thenAnswer { prefs(it.getArgument(0)) }
  }

  fun prefs(name: String): ScreensaverTestPrefs = files.getOrPut(name) { ScreensaverTestPrefs() }
}
