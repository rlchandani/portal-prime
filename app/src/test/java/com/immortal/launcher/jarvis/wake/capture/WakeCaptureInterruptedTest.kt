/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito

/** A training take lasts up to a minute: it must not go on when nobody sees the page any more. */
class WakeCaptureInterruptedTest {
  private fun withController(test: (WakeCaptureController, WakeCaptureSession) -> Unit) {
    Mockito.mockStatic(Looper::class.java).use { Mockito.mockConstruction(Handler::class.java).use {
      Mockito.mockConstruction(WakeCaptureSession::class.java).use { sessions ->
        val store = Mockito.mock(WakeCaptureStore::class.java) { call ->
          if (call.method.returnType == Boolean::class.javaPrimitiveType) true else Mockito.RETURNS_DEFAULTS.answer(call)
        }
        val controller = WakeCaptureController(store, Mockito.mock(WakeCaptureFacts::class.java)) { 1_000L }
        test(controller, sessions.constructed().single())
      }
    } }
  }

  @Test fun theTakeEndsAndThePromptCanBeRecordedAgain() = withController { controller, session ->
    controller.giveConsent()
    val prompt = controller.ui.value.prompt
    controller.recordCurrent()
    assertEquals(Phase.RECORDING, controller.ui.value.phase)
    controller.interrupted()
    Mockito.verify(session).cancel()
    Mockito.verify(session, Mockito.never()).finish()
    assertEquals(Phase.READY, controller.ui.value.phase)
    assertEquals("not counted as done", prompt, controller.ui.value.prompt)
  }

  @Test fun withoutATakeNothingChanges() = withController { controller, session ->
    controller.interrupted()
    assertEquals("consent is still asked", Phase.CONSENT, controller.ui.value.phase)
    Mockito.verify(session, Mockito.never()).cancel()
  }
}
