/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import android.media.AudioRecord
import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** Preparing the microphone takes a moment. A take cancelled meanwhile must not open it. */
class WakeCaptureSessionStartTest {
  private val record = Mockito.mock(AudioRecord::class.java)
  private val failures = mutableListOf<String>()

  /** What the recording thread does once the microphone is prepared, with the take still wanted ([live]) or not. */
  private fun prepared(live: Boolean) {
    Mockito.mockStatic(Looper::class.java).use {
      Mockito.mockConstruction(Handler::class.java) { handler, _ ->
        Mockito.doAnswer { it.getArgument<Runnable>(0).run(); true }.`when`(handler).post(Mockito.any())
      }.use {
        val session = WakeCaptureSession(object : WakeCaptureSession.Events {
          override fun onCaptured(pcm: ByteArray) = error("nothing was recorded")
          override fun onFailed(reason: String) { failures += reason }
        })
        session.javaClass.getDeclaredField("live").apply { isAccessible = true }.setBoolean(session, live)
        session.javaClass.getDeclaredMethod("capture", AudioRecord::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(session, record, 3_200)
      }
    }
  }

  @Test fun aCancelledTakeNeverOpensTheMicrophone() {
    prepared(live = false)
    Mockito.verify(record, Mockito.never()).startRecording()
    assertEquals(emptyList<String>(), failures)
  }

  @Test fun aWantedTakeDoes() {
    prepared(live = true)
    Mockito.verify(record).startRecording()
    assertTrue("the mock doesn't record: $failures", failures.isNotEmpty())
  }
}
