/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

class CoverKeeperTest {
  private var prepared = 0
  private val keeper = CoverKeeper { prepared++; Mockito.mock(Bitmap::class.java) }
  private val song = CoverKeeper.Song("com.synthetic.player", "id1", "Song", "Artist", "Album")

  /** A new copy each time; [pixel] tells pictures apart. */
  private fun picture(width: Int = 640, height: Int = 640, pixel: (Int, Int) -> Int = { x, y -> x * 31 + y }): Bitmap =
      Mockito.mock(Bitmap::class.java).also { b ->
        `when`(b.width).thenReturn(width)
        `when`(b.height).thenReturn(height)
        `when`(b.getPixel(Mockito.anyInt(), Mockito.anyInt())).thenAnswer {
          val x = it.getArgument<Int>(0)
          val y = it.getArgument<Int>(1)
          require(x in 0 until width && y in 0 until height)
          pixel(x, y)
        }
      }

  @Test fun theSameSongKeepsItsCoverHoweverOftenItIsAskedFor() {
    val first = keeper.of(song, picture())
    repeat(5) { assertSame(first, keeper.of(song, picture())) }
    assertEquals(1, prepared)
  }

  @Test fun anythingElseIsANewCover() {
    for (other in listOf(song.copy(source = "com.synthetic.other"), song.copy(mediaId = "id2"), song.copy(title = "Next"),
        song.copy(artist = "Other"), song.copy(album = "Live"))) {
      val first = keeper.of(song, picture())
      assertNotSame("$other", first, keeper.of(other, picture()))
    }
    assertNotSame(keeper.of(song, picture()), keeper.of(song, picture(width = 600)))
  }

  @Test fun theRightCoverAfterTheOldOneUnderTheNewTitleIsShown() {
    val next = song.copy(title = "Next")
    val stale = keeper.of(next, picture())
    val right = keeper.of(next, picture { x, y -> x * 31 + y + 1 })
    assertNotSame(stale, right)
    assertSame(right, keeper.of(next, picture { x, y -> x * 31 + y + 1 }))
  }

  @Test fun aDifferenceInOneCornerIsSeen() {
    val first = keeper.of(song, picture { _, _ -> 0 })
    assertNotSame(first, keeper.of(song, picture { x, y -> if (x > 560 && y > 560) 1 else 0 }))
  }

  @Test fun tinyPicturesAreReadInsideTheirEdges() {
    val first = keeper.of(song, picture(width = 1, height = 3))
    assertSame(first, keeper.of(song, picture(width = 1, height = 3)))
  }

  @Test fun aPictureThatCannotBeReadIsPreparedEachTime() {
    val hidden = { picture { _, _ -> throw IllegalStateException("hardware bitmap") } }
    assertNotSame(keeper.of(song, hidden()), keeper.of(song, hidden()))
  }

  @Test fun aRecycledCoverIsNotHandedOutAgain() {
    val first = keeper.of(song, picture())
    `when`(first.isRecycled).thenReturn(true)
    assertNotSame(first, keeper.of(song, picture()))
  }

  @Test fun itIsLetGoWhenTheSessionEnds() {
    val first = keeper.of(song, picture())
    keeper.clear()
    assertNotSame(first, keeper.of(song, picture()))
  }
}
