/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttExtraEntitiesTest {
  private val every = MqttExtra.entries.toSet()

  private fun config(e: MqttExtra) = MqttExtraEntities.config(e, "abc", JSONObject().put("name", "Kitchen"), 15)

  @Test fun offAndNeverUsedSendsNothing() =
      assertEquals(MqttExtraEntities.Plan(emptyList(), emptyList()), MqttExtraEntities.plan(false, every, emptySet()))

  @Test fun switchingOffClearsExactlyWhatWasPublished() {
    val plan = MqttExtraEntities.plan(false, every, setOf("mic_mute", "illuminance", "from_a_later_version"))
    assertEquals(listOf(MqttExtra.MIC_MUTE, MqttExtra.ILLUMINANCE), plan.clear)
    assertTrue(plan.publish.isEmpty())
  }

  @Test fun onlyRealHardwareIsAdvertisedAndLostHardwareIsCleared() {
    val plan = MqttExtraEntities.plan(true, setOf(MqttExtra.MIC_MUTE), setOf("mic_mute", "media_volume"))
    assertEquals(listOf(MqttExtra.MIC_MUTE), plan.publish)
    assertEquals(listOf(MqttExtra.VOLUME), plan.clear)
  }

  /** Changing any of these strands the entity a household already has. */
  @Test fun idsAndTopicsArePinned() {
    assertEquals(listOf("number/media_volume", "switch/speaker_mute", "binary_sensor/mic_mute", "sensor/illuminance",
        "sensor/temperature", "sensor/humidity", "sensor/pressure"), MqttExtra.entries.map { "${it.component}/${it.key}" })
    assertEquals("homeassistant/number/immortal_abc/media_volume/config",
        MqttExtraEntities.configTopic(MqttExtra.VOLUME, "abc"))
    assertEquals("immortal_abc_media_volume", config(MqttExtra.VOLUME).getString("unique_id"))
    assertEquals(15, config(MqttExtra.VOLUME).getInt("max"))
  }

  @Test fun everyEntityGoesUnavailableWithThePortal() = every.forEach {
    assertEquals("immortal/abc/availability", config(it).getString("availability_topic"))
    assertEquals("immortal/abc/${it.key}/state", config(it).getString("state_topic"))
  }

  @Test fun theMicrophoneCanBeReadButNeverChanged() {
    assertFalse(config(MqttExtra.MIC_MUTE).has("command_topic"))
    listOf("ON", "OFF", "1", "").forEach { assertNull(MqttExtraEntities.command("mic_mute", it, 15)) }
  }

  @Test fun volumeCommandsAreClampedAndJunkIsIgnored() {
    fun volume(p: String) = (MqttExtraEntities.command("media_volume", p, 15) as? MqttExtraEntities.Command.Volume)?.step
    assertEquals(7, volume(" 7.0 "))
    assertEquals(15, volume("999"))
    assertEquals(0, volume("-3"))
    listOf("", "loud", "NaN", "Infinity").forEach { assertNull(it, volume(it)) }
    assertEquals(MqttExtraEntities.Command.SpeakerMute(true), MqttExtraEntities.command("speaker_mute", "on", 15))
    assertNull(MqttExtraEntities.command("speaker_mute", "toggle", 15))
  }

  @Test fun aBurstSendsTheFirstAndTheLastValueOnly() {
    val gate = MqttStateGate()
    assertEquals(0L, gate.offer("v", "1", 1_000, 500))
    assertEquals("1", gate.take("v", 1_000))
    assertEquals(400L, gate.offer("v", "2", 1_100, 500))
    assertNull("already scheduled", gate.offer("v", "3", 1_200, 500))
    assertNull("not due", gate.take("v", 1_400))
    assertEquals("3", gate.take("v", 1_500))
    assertNull(gate.take("v", 1_600))
  }

  @Test fun unchangedOrRevertedValuesSendNothing() {
    val gate = MqttStateGate()
    gate.offer("v", "1", 0, 500); gate.take("v", 0)
    assertNull(gate.offer("v", "1", 9_000, 500))
    gate.offer("v", "2", 100, 500)
    assertNull(gate.offer("v", "1", 200, 500))
    assertNull(gate.take("v", 500))
  }

  @Test fun aForgottenValueIsRepeatedButKeepsTheGap() {
    val gate = MqttStateGate()
    gate.offer("v", "5", 0, 500); gate.take("v", 0)
    gate.forget("v")
    assertEquals(400L, gate.offer("v", "5", 100, 500))
    assertEquals("5", gate.take("v", 500))
  }

  @Test fun anUrgentChangeOvertakesASlowOneOnce() {
    val gate = MqttStateGate()
    gate.offer("lux", "5", 0, 30_000); gate.take("lux", 0)
    assertEquals(29_000L, gate.offer("lux", "7", 1_000, 30_000))
    assertEquals(500L, gate.offer("lux", "400", 1_500, 2_000))
    assertEquals("400", gate.take("lux", 2_000))
    assertNull("the slow timer finds nothing", gate.take("lux", 30_000))
  }

  @Test fun lightNoiseIsDroppedAndALampIsFast() {
    fun gap(sent: Double?, next: Double) = MqttAmbientPolicy.gapMs(MqttExtra.ILLUMINANCE, sent, next)
    assertNull(gap(200.0, 215.0))
    assertNull(gap(0.0, 0.4))
    assertEquals(MqttAmbientPolicy.DRIFT_GAP_MS, gap(200.0, 230.0))
    assertEquals(MqttAmbientPolicy.JUMP_GAP_MS, gap(5.0, 400.0))
    assertEquals(MqttAmbientPolicy.JUMP_GAP_MS, gap(400.0, 0.0))
    assertNull(MqttAmbientPolicy.gapMs(MqttExtra.TEMPERATURE, 21.4, 21.5))
    assertEquals(MqttAmbientPolicy.DRIFT_GAP_MS, MqttAmbientPolicy.gapMs(MqttExtra.TEMPERATURE, 21.4, 21.7))
  }

  @Test fun readingsUseADotDecimalInEveryLocale() {
    val original = Locale.getDefault()
    try {
      Locale.setDefault(Locale.GERMANY)
      assertEquals("21.4", MqttAmbientPolicy.format(MqttExtra.TEMPERATURE, 21.44))
      assertEquals("415", MqttAmbientPolicy.format(MqttExtra.ILLUMINANCE, 414.6))
      assertNull(MqttAmbientPolicy.format(MqttExtra.ILLUMINANCE, Double.NaN))
    } finally {
      Locale.setDefault(original)
    }
  }
}
