/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IconFillCacheTest {
  @Test fun anIconIsMeasuredOncePerPackageAndVersion() {
    val cache = IconFillCache()
    var scans = 0
    repeat(3) { assertTrue(cache.filled("app/Main", 1L) { scans++; true }) }
    assertEquals(1, scans)
    assertFalse("an update is measured again", cache.filled("app/Main", 2L) { scans++; false })
    assertFalse(cache.filled("other/Main", 2L) { scans++; false })
    assertEquals(3, scans)
  }

  @Test fun anUnknownVersionIsNeverKept() {
    val cache = IconFillCache()
    var scans = 0
    repeat(2) { cache.filled("app/Main", null) { scans++; true } }
    assertEquals(2, scans)
  }
}
