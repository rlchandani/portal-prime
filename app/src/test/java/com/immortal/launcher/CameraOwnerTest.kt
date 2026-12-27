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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One lease for camera 0: who wins against whom, and that a failure never keeps the camera taken. */
class CameraOwnerTest {
  private val warnings = mutableListOf<String>()
  private val leases = CameraLeases { warnings += it }

  @Test fun theOrderIsTheAgreedOne() = assertEquals(
      listOf("CALL", "VIDEO_MESSAGE", "FACE_SETUP", "FACE_GLANCE", "ROOM_PICTURE", "WAVE"), CameraUser.values().map { it.name })

  @Test fun everyPairOfUsers() {
    for (first in CameraUser.values()) for (second in CameraUser.values()) {
      val pair = "$first then $second"
      val leases = CameraLeases { warnings += it }
      var lost = 0
      val a = checkNotNull(leases.acquire(first) { lost++ })
      val b = leases.acquire(second) {}
      if (first.ordinal < second.ordinal) {
        assertNull(pair, b)
        assertTrue(pair, a.held)
        assertEquals(pair, 0, lost)
      } else {
        assertTrue(pair, b!!.held)
        assertFalse(pair, a.held)
        assertEquals(pair, 1, lost)
      }
    }
  }

  @Test fun aReleasedCameraIsFreeForAnyone() {
    val call = leases.acquire(CameraUser.CALL) {}!!
    assertNull(leases.acquire(CameraUser.WAVE) {})
    call.release()
    assertFalse(call.held)
    assertNotNull(leases.acquire(CameraUser.WAVE) {})
  }

  @Test fun aLateReleaseByTheLoserKeepsTheWinner() {
    val glance = leases.acquire(CameraUser.FACE_GLANCE) {}!!
    val call = leases.acquire(CameraUser.CALL) {}!!
    glance.release()
    assertTrue(call.held)
    call.release()
    call.release()
    assertNotNull(leases.acquire(CameraUser.ROOM_PICTURE) {})
  }

  @Test fun aLoserThatFailsDoesNotStopTheWinner() {
    leases.acquire(CameraUser.WAVE) { error("broken") }
    assertTrue(leases.acquire(CameraUser.CALL) {}!!.held)
    assertEquals(1, warnings.size)
  }

  @Test fun aLoserMayReleaseWhileItIsBeingTold() {
    lateinit var wave: CameraLease
    wave = leases.acquire(CameraUser.WAVE) { wave.release() }!!
    assertTrue(leases.acquire(CameraUser.FACE_GLANCE) {}!!.held)
    assertFalse(wave.held)
  }

  // --- wave gives way and comes back --------------------------------------------------------------

  /** What [GestureCamera] does with the lease, without the camera. */
  private inner class Wave {
    var lease: CameraLease? = null
    var starts = 0

    fun start() {
      lease = leases.acquire(CameraUser.WAVE) { lease = null; leases.whenFree(::start) }
      if (lease == null) leases.whenFree(::start) else starts++
    }
  }

  @Test fun waveComesBackWhenTheCameraIsFreeAgain() {
    val wave = Wave().apply { start() }
    val picture = leases.acquire(CameraUser.ROOM_PICTURE) {}!!
    assertNull(wave.lease)
    picture.release()
    assertTrue(wave.lease!!.held)
    assertEquals(2, wave.starts)
  }

  @Test fun waveWaitsThroughAHandOverAndStartsOnce() {
    val glance = leases.acquire(CameraUser.FACE_GLANCE) {}!!
    val wave = Wave().apply { start() }
    val call = leases.acquire(CameraUser.CALL) {}!!
    glance.release()
    assertEquals(0, wave.starts)
    call.release()
    assertEquals(1, wave.starts)
    assertTrue(wave.lease!!.held)
  }

  @Test fun waitingForAFreeCameraRunsAtOnceAndOnlyOnce() {
    var runs = 0
    leases.whenFree { runs++ }
    assertEquals(1, runs)
    leases.acquire(CameraUser.CALL) {}!!.release()
    assertEquals(1, runs)
  }

  @Test fun oneBrokenWaiterDoesNotStopTheNext() {
    val call = leases.acquire(CameraUser.CALL) {}!!
    var ran = false
    leases.whenFree { error("broken") }
    leases.whenFree { ran = true }
    call.release()
    assertTrue(ran)
  }

  // --- everyone goes through it --------------------------------------------------------------------

  private val sources = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
      .first { it.isDirectory }

  @Test fun everyFileThatOpensACameraAsksFirstAndGivesTheLeaseBack() {
    val opens = Regex("""\w\.openCamera\(|\.createCapturer\(|Camera\.open\(""")
    val users = sources.walkTopDown().filter { it.extension == "kt" && opens.containsMatchIn(it.readText()) }.toList()
    assertEquals(setOf("CallingMedia.kt", "CallMessageRecorder.kt", "GestureCamera.kt", "WhosThereCamera.kt"), users.map { it.name }.toSet())
    users.forEach { f ->
      val text = f.readText()
      assertTrue("${f.name} must ask CameraOwner", "CameraOwner.acquire(" in text)
      assertTrue("${f.name} must release its lease", "?.release()" in text)
    }
  }

  @Test fun nothingAsksForARoomPictureYet() {
    val askers = sources.walkTopDown().filter { it.extension == "kt" && "CameraUser.ROOM_PICTURE" in it.readText() }.map { it.name }.toList()
    assertTrue("$askers", askers.isEmpty())
  }
}
