/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

/** What a window change leads to asks another app's window on the worker, not where the change is heard. */
class ForeignWindowsTest {
  private val worker = ForeignWindows.worker
  private val answer = ForeignWindows.answer
  private val questions = ArrayDeque<Runnable>()
  private val stock = DreamPolicy.inStockHandoff
  private val portalHome = DreamPolicy.portalHomeHandoff

  init {
    ForeignWindows.worker = Executor { questions += it }
    ForeignWindows.answer = Executor { }
  }

  @After fun restore() {
    ForeignWindows.worker = worker
    ForeignWindows.answer = answer
    DreamPolicy.inStockHandoff = stock
    DreamPolicy.portalHomeHandoff = portalHome
    RemoteInput.unregister()
  }

  @Test fun theRealWorkerIsAnotherThreadAndOnlyOne() {
    ForeignWindows.worker = worker
    val threads = java.util.concurrent.ConcurrentLinkedQueue<Thread>()
    val done = java.util.concurrent.CountDownLatch(3)
    repeat(3) { worker.execute { threads += Thread.currentThread(); done.countDown() } }
    assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
    assertEquals(1, threads.toSet().size)
    assertTrue(Thread.currentThread() !in threads)
  }

  @Test fun looksDoNotPileUpAndAFailureEndsNone() {
    var looks = 0
    lateinit var look: OneLook
    look = OneLook {
      looks++
      if (looks == 1) { repeat(5) { look.ask() }; throw IllegalStateException("gone") }
    }
    repeat(3) { look.ask() }
    assertEquals(0, looks)
    assertEquals(1, questions.size)
    runCatching { questions.removeFirst().run() }
    assertEquals("one more for all that came meanwhile", 1, questions.size)
    questions.removeFirst().run()
    assertEquals(2, looks)
    assertTrue(questions.isEmpty())
    look.ask()
    assertEquals(1, questions.size)
  }

  private fun onAndroid(test: () -> Unit) {
    Mockito.mockStatic(SystemClock::class.java).use {
      Mockito.mockStatic(Looper::class.java).use {
        Mockito.mockStatic(Log::class.java).use { test() }
      }
    }
  }

  /** Meta's Home in front, asked to leave its ambient mode. [whenAsked] runs while it is being asked. */
  private fun clicks(whenAsked: () -> Unit): Int {
    val node = Mockito.mock(AccessibilityNodeInfo::class.java)
    `when`(node.isVisibleToUser).thenReturn(true)
    `when`(node.isClickable).thenReturn(true)
    `when`(node.isEnabled).thenReturn(true)
    `when`(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)).thenReturn(true)
    val root = Mockito.mock(AccessibilityNodeInfo::class.java)
    `when`(root.packageName).thenReturn("com.facebook.alohaapps.launcher")
    `when`(root.findAccessibilityNodeInfosByViewId(Mockito.anyString())).thenReturn(listOf(node))
    val service = Mockito.mock(AccessibilityService::class.java)
    `when`(service.rootInActiveWindow).thenAnswer { whenAsked(); root }
    RemoteInput.register(service)
    DreamPolicy.inStockHandoff = true
    DreamPolicy.portalHomeHandoff = true
    val session = RemoteInput::class.java.getDeclaredField("portalAmbientExit").apply { isAccessible = true }
        .get(RemoteInput) as PortalAmbientExitSession
    session.request(DreamPolicy.currentBridgeTicket(), 0L)
    try {
      repeat(3) { RemoteInput.portalHomeWindowChanged() }
      Mockito.verify(service, Mockito.never()).rootInActiveWindow
      assertEquals(1, questions.size)
      questions.removeFirst().run()
      Mockito.verify(service).rootInActiveWindow
      return Mockito.mockingDetails(node).invocations.count { it.method.name == "performAction" }
    } finally {
      session.request(-1L, 0L)
      session.attempt(DreamPolicy.currentBridgeTicket(), false, 0L) { null } // nothing is left pending
    }
  }

  @Test fun metasHomeIsAskedOnTheWorkerAndClickedOnlyWhileThatIsStillWanted() = onAndroid {
    assertEquals(1, clicks {})
    assertEquals("the handoff ended while it was asked", 0, clicks { DreamPolicy.inStockHandoff = false })
  }

  @Test fun theInstallersDialogIsLookedAtOnTheWorker() = onAndroid {
    Mockito.mockConstruction(Handler::class.java).use { handlers ->
      val service = InstallConfirmService()
      val main = handlers.constructed().single()
      val event = Mockito.mock(AccessibilityEvent::class.java)
      `when`(event.packageName).thenReturn("com.android.packageinstaller")
      val lease = InstallAutoConfirm.arm()
      try {
        repeat(3) { service.onAccessibilityEvent(event) }
        assertEquals(1, questions.size)
        Mockito.verifyNoInteractions(main)
        questions.removeFirst().run()
        Mockito.verify(main).postDelayed(Mockito.any(Runnable::class.java), Mockito.anyLong())
      } finally { InstallAutoConfirm.disarm(lease) }
    }
  }
}
