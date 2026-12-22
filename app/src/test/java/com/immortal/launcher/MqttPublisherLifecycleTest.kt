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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** Settings applied while connected, and switching MQTT off, against a recorded client. */
class MqttPublisherLifecycleTest {
  private val stored = HashMap<String, Any?>()
  private val sent = CopyOnWriteArrayList<String>()
  private val closed = CountDownLatch(1)
  private val client = Mockito.mock(MqttClient::class.java)

  private fun withPublisher(block: (MqttPublisher) -> Unit) {
    val prefs = Mockito.mock(SharedPreferences::class.java)
    Mockito.`when`(prefs.getString(Mockito.anyString(), Mockito.any())).thenAnswer {
      if (it.getArgument<String>(0) == "device_id") "abc" else stored[it.getArgument(0)] ?: it.getArgument(1)
    }
    Mockito.`when`(prefs.getInt(Mockito.anyString(), Mockito.anyInt())).thenAnswer { stored[it.getArgument(0)] ?: it.getArgument(1) }
    Mockito.`when`(prefs.getBoolean(Mockito.anyString(), Mockito.anyBoolean())).thenAnswer {
      stored[it.getArgument(0)] ?: it.getArgument(1)
    }
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(prefs)
    Mockito.doAnswer { sent += "${it.getArgument<String>(0)}=${it.getArgument<String>(1)}"; null }.`when`(client)
        .publish(Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean())
    Mockito.doAnswer { sent += "DISCONNECT"; null }.`when`(client).disconnect()
    Mockito.doAnswer { closed.countDown(); null }.`when`(client).close()
    stored["host"] = "broker"
    Mockito.mockStatic(Log::class.java).use {
      Mockito.mockStatic(Looper::class.java).use { loops ->
        loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(Mockito.mock(Looper::class.java))
        Mockito.mockConstruction(Handler::class.java).use {
          val publisher = MqttPublisher(context)
          set(publisher, "running", true)
          assertTrue(adopt(publisher, MqttEndpoint.load(context)))
          block(publisher)
        }
      }
    }
  }

  @Test fun aChangedBrokerOrLoginDropsTheOldConnection() = withPublisher {
    stored["password"] = "new"
    it.reconcile()
    assertTrue(closed.await(5, TimeUnit.SECONDS))
  }

  @Test fun applyingUnchangedSettingsLeavesTheConnectionAloneAndSendsNothing() = withPublisher {
    it.reconcile()
    assertFalse(closed.await(300, TimeUnit.MILLISECONDS))
    assertEquals(emptyList<String>(), sent.toList())
  }

  @Test fun switchingOffClearsTheEntitiesThenSaysOffline() = withPublisher {
    it.stop(removeFromHa = true)
    assertEquals(listOf("immortal/abc/availability=offline", "DISCONNECT"), sent.takeLast(2))
    assertTrue("homeassistant/binary_sensor/immortal_abc/presence/config=" in sent)
  }

  /** The handshake can finish just after the user switched MQTT off; announcing then orphans entities. */
  @Test fun aConnectionThatFinishesAfterStopIsNotUsed() = withPublisher {
    it.stop(removeFromHa = false)
    assertFalse(adopt(it, MqttEndpoint("broker", 1883, "", "", false, true)))
  }

  @Test fun theEndpointNeverPrintsTheLogin() =
      assertEquals("h:1883", MqttEndpoint("h", 1883, "user", "secret", false, true).toString())

  private fun set(target: Any, name: String, value: Any?) =
      target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)

  private fun adopt(publisher: MqttPublisher, endpoint: MqttEndpoint): Boolean =
      publisher.javaClass.getDeclaredMethod("adopt", MqttClient::class.java, MqttEndpoint::class.java)
          .apply { isAccessible = true }.invoke(publisher, client, endpoint) as Boolean
}
