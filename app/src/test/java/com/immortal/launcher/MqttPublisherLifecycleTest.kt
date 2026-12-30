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

  /** Stubbed once: a second round in one test must not stub what the first round's close thread still calls. */
  init {
    Mockito.doAnswer { sent += "${it.getArgument<String>(0)}=${it.getArgument<String>(1)}"; null }.`when`(client)
        .publish(Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean())
    Mockito.doAnswer { sent += "DISCONNECT"; null }.`when`(client).disconnect()
    Mockito.doAnswer { closed.countDown(); null }.`when`(client).close()
  }

  private fun withPublisher(adopted: Boolean = true, block: (MqttPublisher) -> Unit) {
    val prefs = Mockito.mock(SharedPreferences::class.java)
    Mockito.`when`(prefs.getString(Mockito.anyString(), Mockito.any())).thenAnswer {
      if (it.getArgument<String>(0) == "device_id") "abc" else stored[it.getArgument(0)] ?: it.getArgument(1)
    }
    Mockito.`when`(prefs.getInt(Mockito.anyString(), Mockito.anyInt())).thenAnswer { stored[it.getArgument(0)] ?: it.getArgument(1) }
    Mockito.`when`(prefs.getBoolean(Mockito.anyString(), Mockito.anyBoolean())).thenAnswer {
      stored[it.getArgument(0)] ?: it.getArgument(1)
    }
    Mockito.`when`(prefs.getStringSet(Mockito.anyString(), Mockito.any())).thenAnswer {
      stored[it.getArgument(0)] ?: it.getArgument(1)
    }
    val editor = Mockito.mock(SharedPreferences.Editor::class.java)
    Mockito.`when`(prefs.edit()).thenReturn(editor)
    Mockito.`when`(editor.putStringSet(Mockito.anyString(), Mockito.any())).thenAnswer {
      stored[it.getArgument(0)] = it.getArgument<Set<String>>(1)
      editor
    }
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(prefs)
    stored["host"] = "broker"
    Mockito.mockStatic(Log::class.java).use {
      Mockito.mockStatic(Looper::class.java).use { loops ->
        loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(Mockito.mock(Looper::class.java))
        Mockito.mockConstruction(Handler::class.java).use {
          val publisher = MqttPublisher(context)
          set(publisher, "running", true)
          assertTrue(call(publisher, "begin", client, MqttEndpoint.load(context)) as Boolean)
          if (adopted) assertTrue(call(publisher, "adopt", client) as Boolean)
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
    assertFalse(call(it, "adopt", client) as Boolean)
  }

  /** A broker that accepts TCP and then says nothing must not outlive a corrected address. */
  @Test fun aChangedAddressAbortsAConnectionStillBeingMade() = withPublisher(adopted = false) {
    stored["host"] = "right-broker"
    it.reconcile()
    assertTrue(closed.await(5, TimeUnit.SECONDS))
  }

  @Test fun aWriteStuckOnADeadLinkDoesNotHoldBackTheClose() = withPublisher {
    val stuck = CountDownLatch(1)
    try {
      outbox(it).send { stuck.await() }
      stored["host"] = "right-broker"
      it.reconcile()
      assertTrue(closed.await(5, TimeUnit.SECONDS))
    } finally {
      stuck.countDown()
    }
  }

  @Test fun stoppingClosesEvenWhenTheRemovalCannotGetThrough() = withPublisher {
    val stuck = CountDownLatch(1)
    try {
      outbox(it).send { runCatching { stuck.await() } }
      it.stop(removeFromHa = true)
      assertTrue(closed.await(5, TimeUnit.SECONDS))
    } finally {
      stuck.countDown()
    }
  }

  /** On a half-open link the clears vanish without an error; forgetting the keys orphans the entities. */
  @Test fun clearedEntitiesAreForgottenOnlyOnceTheBrokerAnswered() = withPublisher {
    stored["published_extras"] = setOf("mic_mute", "illuminance")
    Mockito.`when`(client.ping()).thenReturn(7L)
    val clear = "homeassistant/binary_sensor/immortal_abc/mic_mute/config="
    call(it, "syncExtras", client)
    assertEquals(1, sent.count { m -> m == clear })
    call(it, "confirmCleared", client, 6L)
    assertEquals(setOf("mic_mute", "illuminance"), stored["published_extras"])
    call(it, "syncExtras", client) // the next connection
    assertEquals("cleared again", 2, sent.count { m -> m == clear })
    call(it, "confirmCleared", Mockito.mock(MqttClient::class.java), 99L)
    assertEquals("another link's answer proves nothing", 2, (stored["published_extras"] as Set<*>).size)
    call(it, "confirmCleared", client, 7L)
    assertEquals(emptySet<String>(), stored["published_extras"])
  }

  @Test fun switchingMqttOffKeepsTheRecordUnlessTheBrokerAnswered() {
    // Stubbed once, before any thread uses the mock: stubbing again while the first round's close
    // thread still calls it can bind the answer to that call instead.
    val broker = java.util.concurrent.atomic.AtomicBoolean()
    Mockito.`when`(client.awaitPong(Mockito.anyLong(), Mockito.anyLong())).thenAnswer { broker.get() }
    listOf(false to setOf("mic_mute"), true to emptySet()).forEach { (answered, left) ->
      stored["published_extras"] = setOf("mic_mute")
      broker.set(answered)
      withPublisher { it.stop(removeFromHa = true) }
      assertEquals(left, stored["published_extras"])
    }
  }

  @Test fun theEndpointNeverPrintsTheLogin() =
      assertEquals("h:1883", MqttEndpoint("h", 1883, "user", "secret", false, true).toString())

  private fun set(target: Any, name: String, value: Any?) =
      target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)

  private fun outbox(publisher: MqttPublisher): MqttOutbox =
      publisher.javaClass.getDeclaredField("outbox").apply { isAccessible = true }.get(publisher) as MqttOutbox

  private fun call(publisher: MqttPublisher, name: String, vararg args: Any): Any? =
      publisher.javaClass.declaredMethods.single { it.name == name }.apply { isAccessible = true }.invoke(publisher, *args)
}
