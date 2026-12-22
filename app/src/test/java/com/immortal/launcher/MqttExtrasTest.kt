/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The Android edge of the extra entities, with the audio and sensor services mocked. */
class MqttExtrasTest {
  private val audio = Mockito.mock(AudioManager::class.java)
  private val sensors = Mockito.mock(SensorManager::class.java)
  private val context = Mockito.mock(Context::class.java)
  private val outbox = MqttOutbox {}
  private val sent = CopyOnWriteArrayList<String>()
  private var step = 5
  private var muted = false
  private var cap = 15
  private var speakerMuted = false
  @Volatile private var clock = 10_000L
  private val extras =
      MqttExtras(context, outbox, Mockito.mock(Handler::class.java), now = { clock },
          allowedStep = { step, _ -> minOf(step, cap) }) { e, v -> sent += "${e.key}=$v" }

  init {
    Mockito.`when`(context.applicationContext).thenReturn(context)
    Mockito.`when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(audio)
    Mockito.`when`(context.getSystemService(Context.SENSOR_SERVICE)).thenReturn(sensors)
    Mockito.`when`(sensors.getDefaultSensor(Sensor.TYPE_LIGHT)).thenReturn(Mockito.mock(Sensor::class.java))
    Mockito.`when`(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).thenReturn(15)
    Mockito.`when`(audio.getStreamVolume(AudioManager.STREAM_MUSIC)).thenAnswer { step }
    Mockito.`when`(audio.isMicrophoneMute).thenAnswer { muted }
    Mockito.`when`(audio.isStreamMute(AudioManager.STREAM_MUSIC)).thenAnswer { speakerMuted }
    Mockito.doAnswer { step = it.getArgument(1); null }.`when`(audio)
        .setStreamVolume(Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())
    outputs()
  }

  private fun outputs(vararg types: Int) {
    val devices = types.map { t -> Mockito.mock(AudioDeviceInfo::class.java).also { Mockito.`when`(it.type).thenReturn(t) } }
    Mockito.`when`(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(devices.toTypedArray())
  }

  private fun started(connected: Boolean = true, block: () -> Unit) {
    Mockito.mockStatic(Log::class.java).use {
      Mockito.mockConstruction(IntentFilter::class.java).use {
        extras.start { connected }
        block()
      }
    }
  }

  private fun settled(): List<String> {
    outbox.finish(5_000) {}
    return sent.toList()
  }

  @Test fun startingSendsTheCurrentAudioStateOnce() = started {
    extras.refreshAudio()
    assertEquals(listOf("media_volume=5", "speaker_mute=OFF", "mic_mute=OFF"), settled())
  }

  @Test fun aMuteChangeIsSentAtOnce() = started {
    outbox.send { clock += 1_000; muted = true }
    extras.refreshAudio()
    assertEquals("mic_mute=ON", settled().last())
  }

  @Test fun onlyRealHardwareIsOffered() {
    assertEquals(setOf(MqttExtra.VOLUME, MqttExtra.SPEAKER_MUTE, MqttExtra.MIC_MUTE, MqttExtra.ILLUMINANCE), extras.available())
    outputs(AudioDeviceInfo.TYPE_HDMI)
    assertEquals(setOf(MqttExtra.MIC_MUTE, MqttExtra.ILLUMINANCE), extras.available())
  }

  @Test fun homeAssistantCanSetTheVolumeButNeverTouchTheMicrophone() = started {
    assertTrue(extras.handle("media_volume", "9"))
    Mockito.verify(audio).setStreamVolume(AudioManager.STREAM_MUSIC, 9, 0)
    assertFalse(extras.handle("mic_mute", "OFF"))
    Mockito.verify(audio, Mockito.never()).isMicrophoneMute = Mockito.anyBoolean()
  }

  @Test fun quietHoursCapAVolumeCommandBeforeItIsHeardAndTheRealLevelIsReported() = started {
    cap = 5 // already playing at 5, so nothing changes, but Home Assistant's slider shows 15
    outbox.send { clock += 1_000 }
    extras.handle("media_volume", "15")
    Mockito.verify(audio).setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
    Mockito.verify(audio, Mockito.never()).setStreamVolume(AudioManager.STREAM_MUSIC, 15, 0)
    assertEquals(2, settled().count { it == "media_volume=5" })
  }

  @Test fun unmutingAtNightNeverBringsBackALouderDaytimeLevel() = started {
    val seen = java.util.concurrent.CountDownLatch(1)
    outbox.send { seen.countDown() }
    seen.await() // the level 5 has been noticed
    speakerMuted = true
    cap = 3
    extras.handle("speaker_mute", "OFF")
    val order = Mockito.inOrder(audio)
    order.verify(audio).setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
    order.verify(audio).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
  }

  @Test fun commandsAreIgnoredWhileTheSettingIsOff() {
    assertFalse(extras.handle("media_volume", "9"))
    Mockito.verify(audio, Mockito.never()).setStreamVolume(Mockito.anyInt(), Mockito.anyInt(), Mockito.anyInt())
  }

  @Test fun stoppingUnregistersAndSilencesWhatWasQueued() = started {
    extras.stop()
    muted = true
    extras.refreshAudio()
    Mockito.verify(context).unregisterReceiver(Mockito.any(BroadcastReceiver::class.java))
    assertFalse("mic_mute=ON" in settled())
  }

  @Test fun aLostConnectionIsNeverWatched() = started(connected = false) {
    assertFalse(extras.running)
    assertEquals(emptyList<String>(), settled())
  }
}
