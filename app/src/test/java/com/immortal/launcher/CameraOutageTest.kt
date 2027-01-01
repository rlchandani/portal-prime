/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** A camera that stopped must be told, also after it has shown pictures: the last one is not "Live". */
class CameraOutageTest {
  /** The tries at which an outage was told. */
  private fun told(vararg pictures: Boolean): List<Int> {
    val outage = CameraOutage(limit = 3)
    return pictures.indices.filter { outage.begins(pictures[it]) }
  }

  @Test fun aCameraThatStopsAfterAPictureIsToldOnce() =
      assertEquals(listOf(3), told(true, false, false, false, false, false, false, false))

  @Test fun anotherOutageAfterANewPictureIsToldAgain() =
      assertEquals(listOf(3, 7), told(true, false, false, false, true, false, false, false))

  @Test fun twoMissedPicturesAreNoOutage() =
      assertEquals(emptyList<Int>(), told(true, false, false, true, false, false, true))

  @Test fun aCameraThatNeverAnsweredIsToldAsBefore() = assertEquals(listOf(2), told(false, false, false, false))
}
