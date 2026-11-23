/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import android.content.Context
import android.provider.Settings
import com.immortal.launcher.FleetConfig
import com.immortal.launcher.jarvis.wake.WakeWordModel

/**
 * The device facts stamped into every take's sidecar so the training task knows which Portal and build a clip came
 * from and which pre-gain the detector runs (so it can reproduce the pipeline). Nothing here is personal beyond the
 * device the owner chose to record on; nothing leaves the Portal except by the owner's own `adb pull`.
 */
internal data class WakeCaptureFacts(
    val portalSerial: String,
    val portalModel: String,
    val appVersion: String,
    val gainStage: String,
) {
  /** Build the sidecar entry for one accepted take. */
  fun entryFor(prompt: WakeCapturePrompt, clipFile: String, timestampMs: Long, pcm: ByteArray): CaptureEntry =
      CaptureEntry(
          clipFile = clipFile,
          promptId = prompt.id,
          kind = prompt.kind,
          phrase = prompt.phrase,
          coaching = prompt.coaching,
          timestampMs = timestampMs,
          portalSerial = portalSerial,
          portalModel = portalModel,
          appVersion = appVersion,
          gainStage = gainStage,
          sampleRate = WakeCapturePlan.SAMPLE_RATE,
          rawRms = WakeCaptureWriter.rms(pcm),
          rawPeak = WakeCaptureWriter.peak(pcm),
      )

  companion object {
    @Suppress("HardwareIds") // A stable local device id, written only into on-device sidecars, never uploaded.
    fun of(context: Context): WakeCaptureFacts {
      val serial = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
      }.getOrNull()?.ifBlank { null } ?: "unknown"
      val model = runCatching { FleetConfig.name(context) }.getOrNull()?.ifBlank { null } ?: "Portal"
      val version = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
      }.getOrNull() ?: "unknown"
      return WakeCaptureFacts(
          portalSerial = serial,
          portalModel = model,
          appVersion = version,
          gainStage = WakeWordModel.BUILD_GAIN_STAGE,
      )
    }
  }
}
