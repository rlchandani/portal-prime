/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/**
 * Hub listeners fire on the main thread, where a socket write throws NetworkOnMainThreadException.
 * It was swallowed, so Home Assistant only caught up on the next 20 s heartbeat.
 */
class MqttPublisherThreadTest {
  @Test fun presenceIsWrittenOffTheCallersThread() = writesOffTheCaller("presence/state") { publisher ->
    field<PresenceHub.Listener>(publisher, "presenceListener").onPresenceChanged(
        PresenceState(Presence.PRESENT, ScreenState.INTERACTIVE, confident = true, sinceMs = 1L))
  }

  @Test fun nowPlayingIsWrittenOffTheCallersThread() = writesOffTheCaller("media_state/state") { publisher ->
    field<NowPlayingHub.Listener>(publisher, "nowPlayingListener").onNowPlaying(null)
  }

  private fun writesOffTheCaller(topicTail: String, fire: (MqttPublisher) -> Unit) {
    val prefs = Mockito.mock(SharedPreferences::class.java)
    Mockito.`when`(prefs.getString("device_id", null)).thenReturn("0011223344556677")
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(prefs)
    val client = Mockito.mock(MqttClient::class.java)
    val writers = CopyOnWriteArrayList<Thread>()
    val written = CountDownLatch(1)
    Mockito.doAnswer {
      writers += Thread.currentThread()
      if (it.getArgument<String>(0).endsWith(topicTail)) written.countDown()
      null
    }.`when`(client).publish(Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean())
    Mockito.mockStatic(Log::class.java).use {
      Mockito.mockStatic(Looper::class.java).use { loops ->
        loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(Mockito.mock(Looper::class.java))
        Mockito.mockConstruction(Handler::class.java).use {
          val publisher = MqttPublisher(context)
          MqttPublisher::class.java.getDeclaredField("client").apply { isAccessible = true }.set(publisher, client)
          fire(publisher)
          assertTrue("$topicTail was never written", written.await(5, TimeUnit.SECONDS))
        }
      }
    }
    writers.forEach { assertNotEquals(Thread.currentThread(), it) }
    assertEquals("one ordered writer", 1, writers.toSet().size)
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> field(target: Any, name: String): T =
      target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target) as T
}
