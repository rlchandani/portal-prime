/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.view.MotionEvent
import com.immortal.launcher.PhotoFrameGesture.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** "Swipe photos": which touches the photo follows, and which of them change it. */
class PhotoSwipeTest {
  private val width = 1920
  private val tracker = PhotoSwipeTracker()

  /** A straight drag from (900, 600) by [dx], [dy] over [ms], a sample every 10 ms. */
  private fun drag(dx: Float, dy: Float = 0f, ms: Long = 400, restMs: Long = 0): PhotoSwipeTracker.End {
    tracker.down(900f, 600f, 0)
    for (t in 10..ms step 10) tracker.move(900f + dx * t / ms, 600f + dy * t / ms, t, width)
    return tracker.up(900f + dx, 600f + dy, ms + restMs, width)
  }

  @Test fun aTapIsStillATap() {
    assertEquals(Kind.TAP, drag(0f, ms = 80).kind)
    assertEquals(Kind.TAP, drag(47f, -47f).kind)
    assertFalse(drag(47f).followed)
    tracker.down(10f, 10f, 0)
    assertEquals("a long press is a tap today too", Kind.TAP, tracker.up(12f, 11f, 4_000, width).kind)
  }

  @Test fun aSlowDragChangesThePhotoFromAQuarterOfTheScreen() {
    assertEquals(Kind.NEXT, drag(-490f, ms = 1_500, restMs = 300).kind)
    assertEquals(Kind.PREVIOUS, drag(490f, ms = 1_500, restMs = 300).kind)
    assertEquals(Kind.NONE, drag(-400f, ms = 1_500, restMs = 300).kind)
  }

  @Test fun aFlickNeedsLessDistanceThanADrag() {
    assertEquals(Kind.NEXT, drag(-260f, ms = 200).kind)
    assertEquals(Kind.PREVIOUS, drag(260f, ms = 200).kind)
  }

  @Test fun anAccidentalBrushChangesNothing() {
    assertEquals("today 121 px was enough", Kind.NONE, drag(-150f, ms = 100).kind)
    assertEquals("a graze, too brief to be meant", Kind.NONE, drag(-600f, ms = 40).kind)
    assertEquals("mostly up and down", Kind.NONE, drag(-500f, 400f).kind)
  }

  @Test fun turningBackBeforeLettingGoKeepsThePhoto() {
    tracker.down(900f, 600f, 0)
    for (t in 10L..300L step 10) tracker.move(900f - 2.4f * t, 600f, t, width)
    for (t in 310L..360L step 10) tracker.move(180f + 3f * (t - 300), 600f, t, width)
    assertEquals(Kind.NONE, tracker.up(360f, 600f, 360, width).kind)
  }

  @Test fun aFollowedTouchThatComesHomeIsNotATap() {
    tracker.down(900f, 600f, 0)
    tracker.move(700f, 600f, 100, width)
    tracker.move(905f, 600f, 400, width)
    val end = tracker.up(905f, 600f, 420, width)
    assertTrue(end.followed)
    assertEquals(Kind.NONE, end.kind)
  }

  @Test fun followingStartsPastTheTapSlopWithoutAJump() {
    tracker.down(900f, 600f, 0)
    assertNull(tracker.move(853f, 600f, 10, width))
    assertEquals(0f, tracker.move(850f, 600f, 20, width)!!, 0f)
    assertEquals(-.5f, tracker.move(850f - 960f, 600f, 200, width)!!, .0001f)
  }

  @Test fun aVerticalStartNeverFollows() {
    tracker.down(900f, 600f, 0)
    assertNull(tracker.move(900f, 700f, 50, width))
    assertNull(tracker.move(600f, 700f, 200, width))
  }

  @Test fun aSecondFingerOrACancelEndsIt() {
    tracker.down(900f, 600f, 0)
    tracker.move(500f, 600f, 100, width)
    assertTrue(tracker.cancel())
    assertNull(tracker.move(300f, 600f, 200, width))
    assertEquals(Kind.NONE, tracker.up(100f, 600f, 300, width).kind)
    assertFalse("nothing left to cancel", tracker.cancel())
  }

  @Test fun inputWithoutMovesStillSwipesAndTaps() {
    tracker.down(1500f, 600f, 0)
    val end = tracker.up(700f, 610f, 300, width)
    assertEquals(Kind.NEXT, end.kind)
    assertFalse(end.followed)
  }

  @Test fun aNarrowScreenKeepsASensibleFlickDistance() {
    tracker.down(400f, 600f, 0)
    assertEquals(Kind.NONE, tracker.up(290f, 600f, 100, 800).kind)
    tracker.down(400f, 600f, 0)
    assertEquals(Kind.NEXT, tracker.up(270f, 600f, 100, 800).kind)
  }

  @Test fun movesAreSentOncePerFrameAndTheLastOneBeforeTheEnd() {
    val log = ArrayList<String>()
    val frames = ArrayList<Runnable>()
    val swipe = PhotoFrameSwipe(width = { 1000 }, onFrame = { frames += it },
        follow = { log += "follow $it" }, release = { log += "${it.kind} ${it.followed}" })
    swipe.touch(event(MotionEvent.ACTION_DOWN, 900f, 0))
    swipe.touch(event(MotionEvent.ACTION_MOVE, 800f, 20))
    swipe.touch(event(MotionEvent.ACTION_MOVE, 700f, 28))
    swipe.touch(event(MotionEvent.ACTION_MOVE, 600f, 36))
    assertEquals("one frame asked for", 1, frames.size)
    frames.removeAt(0).run()
    assertEquals(listOf("follow -0.2"), log)
    swipe.touch(event(MotionEvent.ACTION_MOVE, 500f, 90))
    swipe.touch(event(MotionEvent.ACTION_UP, 500f, 95))
    assertEquals(listOf("follow -0.2", "follow -0.3", "NEXT true"), log)
    frames.removeAt(0).run()
    assertEquals("a late frame moves nothing", 3, log.size)
  }

  @Test fun aFingerWhoseEndIsNeverToldIsLetGo() {
    val log = ArrayList<String>()
    var waiting: Pair<Runnable, Long>? = null
    val swipe = PhotoFrameSwipe({ 1000 }, { it.run() }, {}, { log += "${it.kind} ${it.followed}" },
        later = { task, ms -> waiting = task to ms }, forget = { if (waiting?.first === it) waiting = null })
    swipe.touch(event(MotionEvent.ACTION_DOWN, 900f, 0))
    assertNull("a tap needs none", waiting)
    swipe.touch(event(MotionEvent.ACTION_MOVE, 700f, 20))
    swipe.touch(event(MotionEvent.ACTION_MOVE, 500f, 40))
    assertEquals(PhotoFrameSwipe.LOST_MS, waiting!!.second)
    waiting!!.first.run()
    assertEquals(listOf("NONE true"), log)
    swipe.touch(event(MotionEvent.ACTION_UP, 400f, 60))
    assertEquals("its late end changes nothing", listOf("NONE true", "NONE false"), log)
    listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN).forEach { end ->
      swipe.touch(event(MotionEvent.ACTION_DOWN, 900f, 100))
      swipe.touch(event(MotionEvent.ACTION_MOVE, 500f, 150))
      swipe.touch(event(end, 500f, 160))
      assertNull("ending $end", waiting)
    }
  }

  @Test fun aHiddenHostLetsGo() {
    val log = ArrayList<String>()
    val swipe = PhotoFrameSwipe({ 1000 }, {}, {}, { log += "${it.kind} ${it.followed}" })
    swipe.cancel()
    assertTrue(log.isEmpty())
    swipe.touch(event(MotionEvent.ACTION_DOWN, 900f, 0))
    swipe.touch(event(MotionEvent.ACTION_MOVE, 500f, 50))
    swipe.cancel()
    assertEquals(listOf("NONE true"), log)
  }

  @Test fun thePhotoGivesOnlyALittleWithNothingBesideIt() {
    assertEquals(0f, PhotoSwipeTracker.give(0f), 0f)
    assertTrue(PhotoSwipeTracker.give(1f) in .1f..PhotoSwipeTracker.GIVE)
    assertEquals(-PhotoSwipeTracker.give(.3f), PhotoSwipeTracker.give(-.3f), 0f)
  }

  @Test fun theScriptsAreOptionalCalls() {
    assertEquals("window.immortalSlideshow?.swipe?.(-0.25)", PhotoFrameEngineScript.swipe(-.25f))
    assertEquals("window.immortalSlideshow?.swipeEnd?.('next', 0.5)",
        PhotoFrameEngineScript.swipeEnd(Kind.NEXT, .5f))
    assertEquals("window.immortalSlideshow?.swipeEnd?.('', 0.0)", PhotoFrameEngineScript.swipeEnd(Kind.NONE, 0f))
  }

  private fun event(action: Int, x: Float, time: Long): MotionEvent = Mockito.mock(MotionEvent::class.java).also {
    Mockito.`when`(it.actionMasked).thenReturn(action)
    Mockito.`when`(it.x).thenReturn(x)
    Mockito.`when`(it.y).thenReturn(300f)
    Mockito.`when`(it.eventTime).thenReturn(time)
  }
}
