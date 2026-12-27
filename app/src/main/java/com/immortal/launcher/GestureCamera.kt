/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Contact-free "wave to advance" for the photo frame / recipe view, using the standard
 * Camera2 API only — the Meta Smart Camera SDK (gated behind signature permissions) is
 * never touched. A low-resolution luminance stream is differenced frame-to-frame; a
 * broad burst of motion across the view (a hand wave at 50–100 cm) fires [onWave],
 * debounced so one wave is one event.
 *
 * Deliberately defensive: the front camera is shared on Portal and this runs inside the
 * always-on dream, so *every* path is wrapped — any failure just disables the feature
 * (logs and releases) rather than risking the launcher/dream process. Off by default;
 * the user opts in, and it no-ops without the CAMERA permission.
 *
 * NOTE (experimental): this opens camera 0 without an on-screen preview. On a Portal+ every such open was
 * ended by the system after 7.0 s (docs/research/camera-spike-results-2026-11-17.md, LED policy), so waves
 * can only be seen in the first seconds. While camera 0 is open "Hey Jarvis" pauses (WakePolicy). Other
 * models are untested. It is the least important camera user ([CameraOwner]): it gives way to a call, a message
 * or a glance and starts again when the camera is free; a system disconnect still ends it for good.
 * Settings says so through [FeatureRegistry.WAVE_PHOTO]. Keep the opt-in.
 */
class GestureCamera(
    private val context: Context,
    private val onWave: () -> Unit,
) {
  /** One open of the camera with everything that belongs to it. Lives on its own [thread]. */
  private class Look(val thread: HandlerThread, val handler: Handler, val open: CameraOpen<CameraDevice>) {
    var session: CameraCaptureSession? = null
    var reader: ImageReader? = null
    var prev: IntArray? = null
    @Volatile var running = true
  }

  @Volatile private var lastWaveAt = 0L
  private val main by lazy { Handler(Looper.getMainLooper()) }
  private val turns = WaveTurns<Look>(CameraOwner.leases, { task -> main.postDelayed({ guarded(task) }, RESUME_AFTER_MS) }, ::create,
      { look -> look.handler.post { open(look) } }, ::end)

  /** Begin watching for waves. Safe to call when unsupported/ungranted — it no-ops. */
  fun start() = guarded { turns.start() }

  /** The permission can go, and a look can fail, between a start and coming back after a call as well. */
  private fun guarded(task: () -> Unit) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) !=
        PackageManager.PERMISSION_GRANTED) {
      Log.i(TAG, "no camera permission — gesture control disabled")
      return
    }
    runCatching(task).onFailure {
      Log.w(TAG, "gesture camera start failed", it)
      stop()
    }
  }

  /** Stop and release everything. Idempotent. */
  fun stop() = turns.stop()

  private fun create(lease: CameraLease): Look {
    val thread = HandlerThread("immortal-gesture").apply { start() }
    lateinit var look: Look
    val open = CameraOpen<CameraDevice>(lease, CameraOwner::later, close = { it.close() }, silent = {
      Log.w(TAG, "camera did not answer")
      turns.over(look)
    }, finished = { thread.quitSafely() })
    look = Look(thread, Handler(thread.looper), open)
    return look
  }

  /** Closes [look] on its own thread, so neither the frame nor a call that needs the camera waits for it. */
  private fun end(look: Look) {
    look.running = false
    look.handler.post {
      runCatching { look.session?.close() }
      runCatching { look.open.end() }.onFailure { Log.w(TAG, "camera close failed", it) }
      runCatching { look.reader?.close() }
      look.session = null
      look.reader = null
    }
  }

  private fun pickFrontCamera(manager: CameraManager): String? =
      manager.cameraIdList.firstOrNull {
        manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
            CameraCharacteristics.LENS_FACING_FRONT
      } ?: manager.cameraIdList.firstOrNull()

  /** On [look]'s thread. When the camera was taken meanwhile nothing opens, and [turns] already knows. */
  @Suppress("MissingPermission") // checked in start(); a later loss throws and ends the look
  private fun open(look: Look) {
    if (!look.running) return
    runCatching {
      val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
      val cameraId = pickFrontCamera(manager)
      if (cameraId == null) {
        Log.i(TAG, "no front camera — gesture control disabled")
        turns.over(look)
        return
      }
      look.reader = ImageReader.newInstance(W, H, ImageFormat.YUV_420_888, 2).apply {
        setOnImageAvailableListener({ onFrame(look, it) }, look.handler)
      }
      val began = look.open.begin { manager.openCamera(cameraId, answers(look), CameraOwner.answers) }
      if (!began && look.open.lease.held) turns.over(look) // someone else's open hangs
    }.onFailure {
      Log.w(TAG, "gesture camera start failed", it)
      turns.over(look)
    }
  }

  private fun answers(look: Look) = CameraAnswers(look.handler, object : CameraDevice.StateCallback() {
    override fun onOpened(camera: CameraDevice) {
      // An asynchronous open may finish after its owner suspended/replaced this instance, or gave the camera away.
      if (!look.open.opened(camera)) return
      runCatching { createSession(look, camera) }.onFailure { Log.w(TAG, "session create failed", it); turns.over(look) }
    }
    override fun onDisconnected(camera: CameraDevice) { look.open.gone(camera); turns.over(look) }
    override fun onError(camera: CameraDevice, error: Int) {
      Log.w(TAG, "camera error $error")
      look.open.gone(camera)
      turns.over(look)
    }
  })

  private fun createSession(look: Look, camera: CameraDevice) {
    val surface = look.reader?.surface ?: return
    @Suppress("DEPRECATION")
    camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
      override fun onConfigured(s: CameraCaptureSession) {
        if (!look.running) { runCatching { s.close() }; return }
        look.session = s
        runCatching {
          val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(surface)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
          }
          s.setRepeatingRequest(req.build(), null, look.handler)
        }.onFailure { Log.w(TAG, "repeating request failed", it); turns.over(look) }
      }
      override fun onConfigureFailed(s: CameraCaptureSession) {
        Log.w(TAG, "session configure failed"); turns.over(look)
      }
    }, look.handler)
  }

  // Downsample the Y plane into a GRID×GRID block grid; a wave is a large jump in the
  // summed block-to-block difference, spread across many blocks (not a tiny local change).
  private fun onFrame(look: Look, r: ImageReader) {
    val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
    try {
      if (!look.running) return
      val plane = image.planes[0]
      val buf = plane.buffer
      val rowStride = plane.rowStride
      val width = image.width
      val height = image.height
      val grid = IntArray(GRID * GRID)
      for (gy in 0 until GRID) {
        for (gx in 0 until GRID) {
          val px = (gx + 0.5f) / GRID * width
          val py = (gy + 0.5f) / GRID * height
          val idx = py.toInt() * rowStride + px.toInt()
          grid[gy * GRID + gx] = if (idx in 0 until buf.limit()) (buf.get(idx).toInt() and 0xFF) else 0
        }
      }
      detect(look, grid)
    } finally {
      runCatching { image.close() }
    }
  }

  private fun detect(look: Look, grid: IntArray) {
    val p = look.prev
    look.prev = grid
    if (p == null) return
    var changedBlocks = 0
    var totalDelta = 0
    for (i in grid.indices) {
      val d = abs(grid[i] - p[i])
      if (d > BLOCK_DELTA) { changedBlocks++; totalDelta += d }
    }
    // A wave moves across much of the frame at once.
    val now = System.currentTimeMillis()
    if (changedBlocks >= grid.size / 3 && totalDelta > FRAME_DELTA && now - lastWaveAt > DEBOUNCE_MS) {
      lastWaveAt = now
      runCatching { onWave() }
    }
  }

  private companion object {
    const val TAG = "ImmortalGesture"
    const val W = 320
    const val H = 240
    const val GRID = 12 // 12×12 motion blocks
    const val BLOCK_DELTA = 28 // per-block luminance change that counts as "moved"
    const val FRAME_DELTA = 2200 // summed change across the frame for a wave
    const val DEBOUNCE_MS = 1500L
    const val RESUME_AFTER_MS = 500L // lets the last user finish closing
  }
}
