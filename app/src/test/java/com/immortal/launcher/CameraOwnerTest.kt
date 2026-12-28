/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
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

  @Test fun anOpenUnderALostLeaseDoesNotHappen() {
    val glance = leases.acquire(CameraUser.FACE_GLANCE) {}!!
    val call = leases.acquire(CameraUser.CALL) {}!!
    var opened = 0
    assertFalse(glance.open { opened++ })
    assertTrue(call.open { opened++ })
    assertEquals(1, opened)
  }

  @Test fun aNewUsersOpenWaitsForAnOpenAlreadyUnderWay() {
    val order = CopyOnWriteArrayList<String>()
    val inside = CountDownLatch(1)
    val mayFinish = CountDownLatch(1)
    val glance = leases.acquire(CameraUser.FACE_GLANCE) {}!!
    val slow = thread { glance.open { inside.countDown(); mayFinish.await(10, TimeUnit.SECONDS); order += "glance" } }
    assertTrue(inside.await(10, TimeUnit.SECONDS))
    val call = leases.acquire(CameraUser.CALL) {}!! // taking the lease itself never waits
    val next = thread { call.open { order += "call" } }
    next.join(100)
    assertTrue("the call's open must come last, or the glance's would cut it off", order.isEmpty())
    mayFinish.countDown()
    slow.join(10_000)
    next.join(10_000)
    assertEquals(listOf("glance", "call"), order)
  }

  // --- waiting ---------------------------------------------------------------------------------------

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

  private fun source(name: String) = File(sources, name).readText()

  @Test fun nobodyElseOpensACamera() {
    val opens = Regex("""\w\.openCamera\(|\.createCapturer\(|Camera\.open\(""")
    val users = sources.walkTopDown().filter { it.extension == "kt" && opens.containsMatchIn(it.readText()) }.map { it.name }.toSet()
    assertEquals(setOf("CallingMedia.kt", "CallMessageRecorder.kt", "GestureCamera.kt", "WhosThereCamera.kt"), users)
  }

  @Test fun everyOpenRunsUnderItsLeaseAndEveryEndGivesItBack() {
    // CameraOpen releases the lease in end() (CameraOpenTest); here: each open is inside begin {}, and each teardown calls end().
    val teardown = mapOf("WhosThereCamera.kt" to "private fun release(", "CallMessageRecorder.kt" to "private fun closeCamera(",
        "GestureCamera.kt" to "private fun end(")
    teardown.forEach { (name, function) ->
      val text = source(name)
      assertEquals(name, 1, Regex("""\w\.openCamera\(""").findAll(text).count())
      assertTrue("$name opens inside begin", Regex("""\.begin \{ \w+\.openCamera\(""").containsMatchIn(text))
      assertTrue("$name ends its open", ".end()" in text.substringAfter(function).substringBefore("\n  }"))
    }
    val call = source("CallingMedia.kt")
    assertTrue(Regex("""lease\?\.open \{ cam\.startCapture\(""").containsMatchIn(call))
    assertTrue("dropLease()" in call.substringAfter("private fun stopCamera(").substringBefore("\n  }"))
    assertTrue("a start that fails", "if (capturer == null) dropLease()" in call)
  }

  @Test fun anAnswerFindsSomeoneAfterItsUsersThreadHasEnded() {
    listOf("WhosThereCamera.kt", "CallMessageRecorder.kt", "GestureCamera.kt").forEach { name ->
      val text = source(name)
      assertTrue(name, Regex("""openCamera\([^\n]*, CameraOwner\.answers\) \}""").containsMatchIn(text))
      assertTrue(name, "= CameraAnswers(" in text)
    }
    assertTrue("if (!own.post { answer() }) camera.close()" in source("CameraOwner.kt"))
    val later = source("CameraOwner.kt").substringAfter("fun later(").substringBefore("\n")
    assertTrue("a close that hangs there must not hold up the timers", "timers.postDelayed" in later)
  }

  @Test fun waveComesBackUnderTheSameChecksAsItStarts() {
    val wave = source("GestureCamera.kt")
    assertTrue("fun start() = guarded {" in wave && "postDelayed({ guarded(task) }" in wave)
  }

  @Test fun aVideoMessagePreviewThatRunsTakesTheBusyNoteAway() {
    // Its waiting is CameraWait (CameraOpenTest); this is only the wire to the screen.
    val recorder = source("CallMessageRecorder.kt")
    assertTrue(Regex("""setRepeatingRequest\([^\n]*\.onSuccess \{ events\.onCameraReady\(\) \}""").containsMatchIn(recorder))
    assertTrue("off starts over", "wait.forget()" in recorder.substringAfter("fun camera(on: Boolean)").substringBefore("\n  }"))
    assertTrue("onCameraReady() = main.post { cameraProblem = false }" in source("CallMessageComposer.kt"))
  }

  @Test fun onlyThePictureScreenAsksForARoomPicture() {
    val named = sources.walkTopDown().filter { it.extension == "kt" && "CameraUser.ROOM_PICTURE" in it.readText() }.map { it.name }.toSet()
    assertEquals(setOf("RoomLookActivity.kt"), named)
  }
}
