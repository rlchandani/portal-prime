/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tools › Bedtime story: which paragraph the voice is at, from the answers it gives. */
class StoryPlaceTest {
  private val story = Stories.Story("Title", "", listOf("One.", "Two.", "Three."))
  private val place = StoryPlace("v1", story, byParagraph = true)

  @Test fun itIsOffUntilSwitchedOnAndStaysOn() {
    val context = PrefsPortal().context
    assertFalse(StoryPlaceConfig.load(context).enabled)
    StoryPlaceConfig.setEnabled(context, true)
    assertTrue(StoryPlaceConfig.load(context).enabled)
  }

  @Test fun offTheVoiceGetsTheOldSinglePieceWithTheOldName() {
    val whole = StoryPlace("v1", story, byParagraph = false)
    assertEquals(listOf("Title. One. Two. Three."), whole.pieces)
    assertEquals("v1", whole.id(0))
    assertTrue(whole.started("v1"))
    assertNull("no paragraph stands out", whole.paragraph)
    assertEquals(StoryPlace.Done.FINISHED, whole.done("v1"))
  }

  @Test fun onEveryStoryIsReadWholeAndInOrder() {
    assertEquals(listOf("Title. One.", "Two.", "Three."), place.pieces)
    Stories.ALL.forEach {
      assertEquals(StoryPlace("a", it, byParagraph = false).pieces.single(),
          StoryPlace("a", it, byParagraph = true).pieces.joinToString(" "))
    }
    assertEquals(3, place.pieces.indices.map(place::id).toSet().size)
  }

  @Test fun itMovesWithTheVoiceAndFinishesOnlyAfterTheLastPiece() {
    assertNull(place.paragraph)
    listOf(0, 1).forEach {
      assertTrue(place.started(place.id(it)))
      assertEquals(it, place.paragraph)
      assertEquals(StoryPlace.Done.MORE_TO_COME, place.done(place.id(it)))
      assertEquals("it stays until the next one starts", it, place.paragraph)
    }
    place.started(place.id(2))
    assertEquals(StoryPlace.Done.FINISHED, place.done(place.id(2)))
    assertNull(place.paragraph)
  }

  @Test fun anAnswerFromAnotherReadingChangesNothing() {
    val earlier = StoryPlace("v0", story, byParagraph = true)
    place.started(place.id(0))
    assertNotEquals(earlier.id(2), place.id(2))
    assertFalse(place.started(earlier.id(2)))
    assertEquals(StoryPlace.Done.IGNORED, place.done(earlier.id(2)))
    assertFalse(place.ended(earlier.id(0)))
    assertFalse("nor does the name of a story in one piece", place.started("v1"))
    assertEquals(0, place.paragraph)
  }

  @Test fun aLateStartNeverGoesBack() {
    place.started(place.id(1))
    assertFalse(place.started(place.id(0)))
    assertEquals(1, place.paragraph)
  }

  @Test fun oneFailedOrStoppedPieceEndsTheReading() {
    place.started(place.id(0))
    assertTrue(place.ended(place.id(0)))
    assertNull(place.paragraph)
    assertFalse("the next piece can't start it again", place.started(place.id(1)))
    assertEquals(StoryPlace.Done.IGNORED, place.done(place.id(2)))
    assertFalse("the end is told once", place.ended(place.id(1)))
  }

  @Test fun aParagraphInViewStaysWhereItIs() {
    assertNull(StoryPlace.scrollTo(top = 100, height = 200, now = 0, viewport = 600, max = 1_000))
    assertNull("exactly at the edge", StoryPlace.scrollTo(top = 400, height = 200, now = 0, viewport = 600, max = 1_000))
    assertNull("not measured yet", StoryPlace.scrollTo(top = 100, height = 200, now = 0, viewport = 0, max = 0))
  }

  @Test fun aParagraphOutOfViewComesInWithRoomAboveIt() {
    assertEquals("below", 700, StoryPlace.scrollTo(top = 800, height = 200, now = 0, viewport = 600, max = 1_000))
    assertEquals("above", 100, StoryPlace.scrollTo(top = 200, height = 200, now = 500, viewport = 600, max = 1_000))
    assertEquals("the end of the page", 650, StoryPlace.scrollTo(top = 800, height = 200, now = 0, viewport = 600, max = 650))
    assertEquals("near the top", 0, StoryPlace.scrollTo(top = 50, height = 200, now = 500, viewport = 600, max = 1_000))
  }

  @Test fun aParagraphTallerThanTheScreenStartsAtItsFirstLine() {
    assertEquals(800, StoryPlace.scrollTo(top = 800, height = 900, now = 0, viewport = 600, max = 2_000))
    assertNull("already there", StoryPlace.scrollTo(top = 800, height = 900, now = 800, viewport = 600, max = 2_000))
  }

  /** No Compose on the JVM: that the buttons are outside the scrolled part is read from the source. */
  @Test fun whileFollowingStopReadingIsAboveTheScrolledText() {
    val page = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.exists() }.resolve("ApprovedToolsAudio.kt").readText()
        .substringAfter("private fun ToolsStoryReader(").substringBefore("\n}\n")
    val held = page.indexOf("if (following) buttons()")
    val scrolled = page.indexOf(".verticalScroll(scroll)")
    assertTrue(held in 0 until scrolled)
    assertTrue(page.indexOf("if (!following) buttons()") > scrolled)
    assertTrue("Stop reading" in page.substringAfter("val buttons").substringBefore("if (following) buttons()"))
  }
}
