/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.webrtc.CapturerObserver
import org.webrtc.VideoFrame

/** The video source is disposed right after stop(): a picture that arrives later ends the whole app (seen in a call test on 01-01). */
class CallTestFramesStopTest {
  private val told = CopyOnWriteArrayList<String>()
  private val arrived = CountDownLatch(1)
  private val letGo = CountDownLatch(1)
  private val frame = Mockito.mock(VideoFrame::class.java)

  private val observer = object : CapturerObserver {
    override fun onCapturerStarted(success: Boolean) = Unit
    override fun onCapturerStopped() { told += "stopped" }
    override fun onFrameCaptured(frame: VideoFrame) {
      arrived.countDown()
      untilLetGo()
      told += "picture"
    }
  }

  /** As WebRTC's native code, which doesn't know of Java's interrupts: stop() interrupts this thread. */
  private fun untilLetGo() {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
    var interrupted = false
    while (letGo.count > 0 && System.nanoTime() < end) {
      try { letGo.await(end - System.nanoTime(), TimeUnit.NANOSECONDS) } catch (_: InterruptedException) { interrupted = true }
    }
    if (interrupted) Thread.currentThread().interrupt()
  }

  private val frames = CallTestFrames(observer, 16, 16, FPS) { _, _, _ -> frame }

  @Test fun stoppingWaitsForThePictureOnItsWayAndNoneFollows() {
    frames.start()
    assertTrue(arrived.await(WAIT_S, TimeUnit.SECONDS))
    val stopping = thread { frames.stop() }
    stopping.join(NOT_YET_MS)
    assertTrue("it came back while a picture was handed over", stopping.isAlive)
    letGo.countDown()
    stopping.join(WAIT_S * 1_000)
    assertFalse(stopping.isAlive)
    Thread.sleep(NOT_YET_MS) // several pictures long
    assertEquals(listOf("picture", "stopped"), told.toList())
  }

  /** One that was being painted when it stopped: thrown away, but its memory is given back. */
  @Test fun aPicturePaintedTooLateIsOnlyReleased() {
    frames.stop()
    CallTestFrames::class.java.getDeclaredMethod("frame").apply { isAccessible = true }.invoke(frames)
    assertEquals(listOf("stopped"), told.toList())
    Mockito.verify(frame).release()
  }

  @Test fun stoppingTwiceTellsItOnce() {
    frames.stop(); frames.stop()
    assertEquals(listOf("stopped"), told.toList())
  }

  private companion object {
    const val WAIT_S = 10L
    const val NOT_YET_MS = 300L
    const val FPS = 50
  }
}
