/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** The running dream's side of a press ([RoomLookOverDream]), with the handover itself doubled. */
class DreamPressHandoverTest {
  private var decision: DreamHandoverPolicy.Decision = DreamHandoverPolicy.Decision.HandOver
  private var begins = true

  private fun withDream(photos: Boolean = true, test: (PhotoDreamService, MockedConstruction<DreamHandover>) -> Unit) {
    val dream = Mockito.mock(PhotoDreamService::class.java, Mockito.CALLS_REAL_METHODS)
    if (photos) PhotoDreamService::class.java.getDeclaredField("frame").apply {
      isAccessible = true
      set(dream, Mockito.mock(PhotoFrameController::class.java))
    }
    Mockito.mockStatic(Log::class.java).use {
      Mockito.mockConstruction(DreamHandover::class.java) { made, _ ->
        `when`(made.decideForPress(Mockito.anyBoolean())).thenReturn(decision)
        `when`(made.begin()).thenReturn(begins)
      }.use { test(dream, it) }
    }
  }

  @Test fun onePressStartsOneHandover() = withDream { dream, made ->
    assertTrue(dream.handOverForPress())
    val first = made.constructed().single()
    `when`(first.running).thenReturn(true)
    assertFalse("still under way", dream.handOverForPress())
    assertEquals(1, made.constructed().size)
    dream.giveUpHandover()
    Mockito.verify(first).cancel()
  }

  @Test fun aRefusedHandoverIsNeverBegun() {
    decision = DreamHandoverPolicy.Decision.Shared(IdleFramePolicy.Skip.OVERNIGHT)
    withDream { dream, made ->
      assertFalse(dream.handOverForPress())
      Mockito.verify(made.constructed().single(), Mockito.never()).begin()
    }
  }

  @Test fun aPhotoScreenThatCannotStartLeavesTheDream() {
    begins = false
    withDream { dream, _ -> assertFalse(dream.handOverForPress()) }
  }

  /** Its own first handover is still under way, or it is ending for an alarm. */
  @Test fun aDreamWithoutPhotosOfItsOwnIsLeftAlone() = withDream(photos = false) { dream, made ->
    assertFalse(dream.handOverForPress())
    assertEquals(0, made.constructed().size)
  }

  @Test fun onlyTheDreamWhoseWindowIsThereCounts() {
    val dream = Mockito.mock(PhotoDreamService::class.java)
    ImmortalDreamNavigation.attached(dream)
    try {
      assertSame(dream, ImmortalDreamNavigation.showing())
    } finally {
      ImmortalDreamNavigation.detached(dream)
    }
    assertNull(ImmortalDreamNavigation.showing())
  }
}
