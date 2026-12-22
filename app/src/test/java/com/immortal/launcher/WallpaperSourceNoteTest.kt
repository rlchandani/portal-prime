/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WallpaperSourceNoteTest {
  @Test fun onlyTheScreensaverBackgroundWithoutAFolderNeedsTheNote() {
    assertNotNull(wallpaperSourceNote(WallpaperConfig.SCREENSAVER, usesFolder = false))
    assertNull(wallpaperSourceNote(WallpaperConfig.SCREENSAVER, usesFolder = true))
    assertNull(wallpaperSourceNote(WallpaperConfig.DARK, usesFolder = false))
  }
}
