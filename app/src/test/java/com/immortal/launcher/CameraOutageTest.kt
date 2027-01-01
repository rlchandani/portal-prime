/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.graphics.Bitmap
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** A camera that stopped must be told, also after it has shown pictures: the last one is not "Live". */
class CameraOutageTest {
  private val second = 1_000L

  /** The seconds at which the page was told, looking once a second, with pictures at [pictures]. */
  private fun told(seconds: Int, pictures: Collection<Int>): List<Int> {
    val outage = CameraOutage(tries = 3)
    return (0..seconds).filter { s ->
      if (s in pictures) outage.picture(s * second)
      outage.silent(s * second)
    }
  }

  @Test fun aPictureThatStopsIsToldAfterElevenSecondsAndOnce() = assertEquals(listOf(21), told(120, (0..10).toList()))

  @Test fun anotherOutageAfterNewPicturesIsToldAgain() =
      assertEquals(listOf(21, 61), told(100, (0..10) + (45..50)))

  @Test fun aCameraWithAPictureEveryTenSecondsIsNeverToldToBeGone() =
      assertEquals(emptyList<Int>(), told(120, (0..120 step 10).toList()))

  @Test fun aSlowerCameraIsToldOnceAndThenKeptAtItsOwnPace() =
      assertEquals(listOf(11), told(150, (0..150 step 15).toList()))

  @Test fun anIrregularCameraIsToldOnceAndNotEachTimeItWaits() {
    val uneven = generateSequence(0) { it + 1 }.take(12).flatMap { i -> listOf(i * 20, i * 20 + 2, i * 20 + 5) }.toList()
    assertEquals("15 s, 2 s, 3 s, 15 s ...", listOf(16), told(225, uneven))
  }

  @Test fun evenTheSlowestIsToldInTheEnd() = assertEquals(listOf(11, 100), told(200, listOf(0, 30, 60)))

  @Test fun aCameraThatNeverShowedAPictureIsToldAtTheThirdTry() {
    val outage = CameraOutage(tries = 3)
    assertEquals(listOf(2), (0..9).filter { outage.missed() })
    assertFalse("no picture that could be old", outage.silent(1_000_000L))
  }

  @Test fun aFewFailedTriesRightAfterAPictureAreNotTold() {
    val outage = CameraOutage(tries = 3)
    outage.picture(0L)
    assertTrue((0..9).none { outage.missed() })
  }

  @Test fun theCameraPageDropsTheOldPicture() {
    val bitmap = Mockito.mock(Bitmap::class.java)
    val live = HaLivePicture()
    live.came(bitmap)
    assertSame(bitmap, live.frame)
    live.stopped()
    assertNull("it is not live", live.frame)
    assertTrue(live.failed)
    live.came(bitmap)
    assertSame("the camera is back", bitmap, live.frame)
    assertFalse(live.failed)
    live.left()
    assertNull("nor on coming back to the page", live.frame)
    assertFalse(live.failed)
  }

  @Test fun theDoorbellCardDropsTheOldPicture() {
    val picture = Mockito.mock(ImageView::class.java)
    val text = Mockito.mock(TextView::class.java)
    DoorbellCardPicture.stopped(picture, text)
    Mockito.verify(picture).setImageDrawable(null)
    Mockito.verify(text).visibility = View.VISIBLE
    val bitmap = Mockito.mock(Bitmap::class.java)
    DoorbellCardPicture.came(picture, text, bitmap)
    Mockito.verify(picture).setImageBitmap(bitmap)
    Mockito.verify(text).visibility = View.GONE
  }
}
