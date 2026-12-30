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
import android.os.PowerManager
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

/** The presence entity says ON or OFF and nothing else, and never OFF on somebody because the Portal isn't sure. */
class MqttPresenceTest {
  /** Another test may have left the camera seeing somebody. */
  @Before fun theCameraIsQuiet() = PresenceHub.onMetaQuiet()

  private fun state(presence: Presence, sure: Boolean, screen: ScreenState = ScreenState.INTERACTIVE): PresenceState =
      PresenceState(presence, screen, confident = sure, sinceMs = 1L, source = PresenceSource.PORTAL)

  private val somebody = state(Presence.PRESENT, sure = true)
  private val nobody = state(Presence.ABSENT, sure = true)
  /** Worked out from the screen going dark, where it follows presence. */
  private val switchedOff = state(Presence.ABSENT, sure = true, screen = ScreenState.OFF).copy(source = PresenceSource.PROXY)
  private val unsure = state(Presence.ABSENT, sure = false)
  private val unknown = state(Presence.UNKNOWN, sure = false)

  private fun answers(vararg states: PresenceState, entity: MqttPresence = MqttPresence { false }): List<String> =
      states.map { entity.payload(it) { true } }

  @Test fun onThenUnsureThenOffIsOneChange() =
      assertEquals(listOf("ON", "ON", "ON", "OFF"), answers(somebody, unsure, unsure, nobody))

  @Test fun offThenUnsureThenOnIsOneChange() =
      assertEquals(listOf("OFF", "OFF", "OFF", "ON"), answers(nobody, unsure, unsure, somebody))

  /** The process starts anew while it isn't sure: the state is unknown then, and the entity remembers nothing. */
  @Test fun aRestartInTheMiddleIsOnTheSafeSide() {
    assertEquals(listOf("ON", "ON"), answers(somebody, unsure))
    assertEquals(listOf("ON", "OFF"), answers(unknown, nobody))
    assertEquals(listOf("OFF", "OFF"), answers(nobody, unsure))
    assertEquals("nobody knows who came meanwhile", listOf("ON", "OFF"), answers(unknown, nobody))
    assertEquals("only the publisher is new", listOf("ON", "OFF"), answers(unsure, nobody))
    assertEquals("a dark screen", "OFF", MqttPresence { false }.payload(unknown) { false })
  }

  /** By hand, by the sleep timer or from Home Assistant: all look the same here. */
  @Test fun switchingTheScreenOffIsNoOffWhileTheCameraSeesSomebody() {
    var sees = true
    val entity = MqttPresence { sees }
    assertEquals("ON", entity.payload(somebody) { true })
    assertEquals("ON", entity.payload(switchedOff) { false })
    assertEquals("the screen is lit again", "ON", entity.payload(switchedOff) { true })
    assertEquals("the camera's own nobody", "OFF", entity.payload(nobody) { false })
    assertEquals("ON", entity.payload(switchedOff) { false })
    sees = false
    assertEquals("it sees nobody any more", "OFF", entity.payload(switchedOff) { false })
  }

  @Test fun aDarkScreenEndsADoubtAndLightDoesNotBringItBack() {
    val entity = MqttPresence { false }
    assertEquals(listOf("ON", "ON"), answers(somebody, unsure, entity = entity))
    assertEquals("OFF", entity.payload(unsure) { false })
    assertEquals("OFF", entity.payload(unsure) { true })
    assertEquals("ON", entity.payload(somebody) { true })
  }

  /** 20,000 ways through five states, screen lit or dark, the camera seeing somebody or not. */
  @Test fun offAfterOnAlwaysHasAReason() {
    val steps = listOf(somebody, nobody, switchedOff, unsure, unknown).flatMap { st -> listOf(true, false).flatMap { lit ->
      listOf(true, false).map { sees -> Triple(st, lit, sees) } } }
    val random = java.util.Random(7L)
    repeat(20_000) {
      var sees = false
      val entity = MqttPresence { sees }
      var before = ""
      val way = List(5) { steps[random.nextInt(steps.size)] }
      for ((st, lit, camera) in way) {
        sees = camera
        val now = entity.payload(st) { lit }
        assertTrue("$now after $way", now == "ON" || now == "OFF")
        if (before == "ON" && now == "OFF") assertTrue("$way", st == nobody || (!sees && (!lit || st == switchedOff)))
        if (st == somebody) assertEquals("$way", "ON", now)
        if (st == nobody) assertEquals("$way", "OFF", now)
        before = now
      }
    }
  }

  // --- the publisher ---

  private fun publisher(test: (MqttPublisher, connect: () -> Unit, said: CopyOnWriteArrayList<String>) -> Unit) {
    val prefs = Mockito.mock(SharedPreferences::class.java)
    Mockito.`when`(prefs.getString("device_id", null)).thenReturn("0011223344556677")
    val power = Mockito.mock(PowerManager::class.java)
    Mockito.`when`(power.isInteractive).thenReturn(true)
    val context = Mockito.mock(Context::class.java)
    Mockito.`when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(prefs)
    Mockito.`when`(context.getSystemService(Context.POWER_SERVICE)).thenReturn(power)
    val client = Mockito.mock(MqttClient::class.java)
    val said = CopyOnWriteArrayList<String>()
    Mockito.doAnswer {
      val topic = it.getArgument<String>(0)
      if (topic.endsWith("presence/state") || topic.endsWith("/availability")) said += it.getArgument<String>(1)
      null
    }.`when`(client).publish(Mockito.anyString(), Mockito.anyString(), Mockito.anyBoolean())
    Mockito.mockStatic(Log::class.java).use { Mockito.mockStatic(Looper::class.java).use { loops ->
      loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(Mockito.mock(Looper::class.java))
      Mockito.mockConstruction(Handler::class.java).use {
        val publisher = MqttPublisher(context)
        test(publisher, { field("client").set(publisher, client) }, said)
      }
    } }
  }

  private fun field(name: String) = MqttPublisher::class.java.getDeclaredField(name).apply { isAccessible = true }

  /** Until all that was asked for before has been written. */
  private fun settle(publisher: MqttPublisher) {
    val done = CountDownLatch(1)
    (field("outbox").get(publisher) as MqttOutbox).send { done.countDown() }
    assertTrue(done.await(5, TimeUnit.SECONDS))
  }

  @Test fun whatHappenedWithoutAConnectionCounts() {
    for ((first, answer) in listOf(nobody to "OFF", somebody to "ON")) publisher { publisher, connect, said ->
      val listener = field("presenceListener").get(publisher) as PresenceHub.Listener
      listener.onPresenceChanged(if (first == nobody) somebody else nobody)
      listener.onPresenceChanged(first)
      settle(publisher)
      connect()
      listener.onPresenceChanged(unsure)
      settle(publisher)
      assertEquals(listOf(answer), said)
    }
  }

  /** The broker kept the answer from before the connection was lost; "online" would show it as current. */
  @Test fun theAnswerIsSentBeforeOnline() = publisher { publisher, connect, said ->
    connect()
    MqttPublisher::class.java.getDeclaredMethod("announce", MqttClient::class.java).apply { isAccessible = true }
        .invoke(publisher, field("client").get(publisher))
    assertEquals("$said", 2, said.size)
    assertTrue("$said", said.first() in setOf("ON", "OFF"))
    assertEquals("online", said.last())
  }

  @Test fun itListensFromStartToStopAndNotOnlyWhileConnected() = publisher { publisher, _, _ ->
    val listener = field("presenceListener").get(publisher)
    @Suppress("UNCHECKED_CAST")
    val listeners = PresenceHub::class.java.getDeclaredField("listeners").apply { isAccessible = true }.get(PresenceHub) as List<Any>
    assertFalse(listener in listeners)
    publisher.start() // no broker is set, so it never connects
    try {
      assertEquals(1, listeners.count { it === listener })
    } finally { publisher.stop(removeFromHa = false) }
    assertFalse(listener in listeners)
  }
}
