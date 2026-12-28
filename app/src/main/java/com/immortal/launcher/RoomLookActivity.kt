/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.Manifest
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.immortal.launcher.ui.theme.PortalPrimeTheme
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One picture of this room, in front of the people in it: a countdown anyone can refuse, a live preview, the picture.
 * Opens only with a [RoomLookPass]. [RoomLookSession] decides every step; this feeds it the camera, the clock, the
 * checks and the window, and closes the camera the moment the session leaves [RoomLookStep.Taking].
 *
 * A test picture is held in memory while it is on the screen and wiped at the end. One for Home Assistant goes to
 * [RoomLookAsk.send], which wipes it. Nothing here saves either.
 */
class RoomLookActivity : ComponentActivity() {
  private var ask: RoomLookAsk? = null
  private var session by mutableStateOf<RoomLookSession?>(null)
  private var picture by mutableStateOf<Bitmap?>(null)
  private var camera: WhosThereCamera? = null
  private var askingPermission = false
  private var resumed = false
  /** Read by the checks on their own thread. */
  @Volatile private var front = false
  @Volatile private var brightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
  private val facts by lazy { RoomLookFactsReader(RoomLookAndroidSource(this), { front }, { brightness }) }

  private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
    // Refused or not, the first check says it.
    askingPermission = false
    begin()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    val given = if (savedInstanceState == null) RoomLookPass.shared.take(SystemClock.elapsedRealtime()) else null
    if (given == null) {
      Log.i(TAG, "room picture screen: no pass")
      finish()
      return
    }
    ask = given
    WhosThere.install(this) // so "recognition paused" is known
    setContent {
      PortalPrimeTheme(darkTheme = false) {
        RoomLookScreen(given.title, session, picture, onSurface = ::openCamera, onSurfaceGone = ::closeCamera, onLeave = ::leave)
      }
    }
    if (!WhosThereCamera.granted(this)) {
      askingPermission = true
      permission.launch(Manifest.permission.CAMERA)
    }
    lifecycleScope.launch {
      delay(FOCUS_MS)
      if (session == null && !askingPermission) finish()
    }
  }

  override fun onResume() {
    super.onResume()
    resumed = true
    begin()
  }

  override fun onPause() {
    super.onPause()
    resumed = false
    lostFront()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) begin() else lostFront()
  }

  override fun onStop() {
    super.onStop()
    if (!isFinishing) finish()
  }

  override fun onDestroy() {
    session?.stop(RoomLookEnd.Closed)
    ask?.finished() // also when the countdown never started
    closeCamera()
    wipe()
    super.onDestroy()
  }

  /** The countdown starts once people can see it: in front, with the focus, and no permission question open. */
  private fun begin() {
    val current = ask ?: return
    if (session != null || askingPermission || !resumed || !hasWindowFocus() || isFinishing) return
    look()
    val next = RoomLookSession(SystemClock.elapsedRealtime(), current::finished)
    session = next
    lifecycleScope.launch { next.step.collect { onStep(it) } }
    lifecycleScope.launch {
      while (next.running) {
        look()
        next.tick(SystemClock.elapsedRealtime())
        delay(TICK_MS)
      }
    }
    // Apart from the clock above: a system service that hangs must not keep the camera open.
    lifecycleScope.launch(Dispatchers.Default) {
      while (isActive && next.running) {
        check(current, next)
        delay(CHECK_MS)
      }
    }
  }

  private fun look() {
    front = resumed && hasWindowFocus() && !RoomLookCover.household.showing()
    brightness = window.attributes.screenBrightness
  }

  private fun lostFront() {
    front = false
    session?.stop(RoomLookEnd.Refused(RoomLookRefusal.NOT_IN_FRONT))
  }

  private fun check(current: RoomLookAsk, s: RoomLookSession) =
      s.checked(SystemClock.elapsedRealtime(), current.refusal(RoomLookStore.now(this), facts.read()))

  private fun onStep(step: RoomLookStep) {
    if (step is RoomLookStep.Countdown || step == RoomLookStep.Taking) return
    closeCamera()
    if (step !is RoomLookStep.Ended) return
    Log.i(TAG, "room picture: ${step.end.code}")
    wipe()
    if (step.end.leavesAtOnce) return finish()
    lifecycleScope.launch {
      delay(RoomLookSession.RESULT_MS)
      finish()
    }
  }

  /** "Not now", Close or Back. */
  private fun leave() {
    val s = session
    if (s == null || !s.running) return finish()
    s.stop(if (s.step.value == RoomLookStep.Picture) RoomLookEnd.Closed else RoomLookEnd.NotNow)
  }

  private fun openCamera(preview: Surface) {
    val s = session ?: return
    if (camera != null || s.step.value != RoomLookStep.Taking) return
    camera = WhosThereCamera(this, CameraUser.ROOM_PICTURE, preview, Frames(s)).also { it.open() }
  }

  private fun closeCamera() {
    camera?.close()
    camera = null
  }

  private inner class Frames(private val s: RoomLookSession) : WhosThereCamera.Listener {
    override fun onOpened(openMs: Long) { Log.i(TAG, "room picture: camera open in $openMs ms") }
    override fun wantFrame(): Boolean = s.step.value == RoomLookStep.Taking
    override fun onFrame(frame: YuvFrame) {
      if (s.frame(frame.timestampMs, frame.meanLuma())) keep(frame, s) else frame.wipe()
    }
    override fun onFailed(reason: String) = s.cameraFailed()
  }

  /** Off the camera thread, which has a camera to close. */
  private fun keep(frame: YuvFrame, s: RoomLookSession) {
    val current = ask ?: return frame.wipe()
    // IO: a post to Home Assistant blocks.
    lifecycleScope.launchThenWipe(Dispatchers.IO, wipe = { frame.wipe() }) {
      check(current, s) // once more, right before there is a picture
      val made = if (s.running) compress(frame) else null
      if (current.leaves) return@launchThenWipe send(made, current, s)
      val shown = made?.let(::develop)
      runOnUiThread { show(shown, s) }
    }
  }

  /** The frame isn't needed any more after this, and a post can take a while. */
  private fun compress(frame: YuvFrame): RoomLookPicture? = try {
    RoomLookPicture.from(frame, turn())
  } catch (e: RuntimeException) {
    Log.w(TAG, "room picture not made: ${e.javaClass.simpleName}")
    null
  } finally {
    frame.wipe()
  }

  /** Worker thread. Leaving the screen meanwhile ends the request, and with it the post. */
  private fun send(made: RoomLookPicture?, current: RoomLookAsk, s: RoomLookSession) {
    if (made == null) {
      s.taken(false, SystemClock.elapsedRealtime())
      return
    }
    if (!s.sending(SystemClock.elapsedRealtime())) return made.wipe()
    val result = runCatching { current.send(made, { RoomLookStore.now(this) }, { facts.read() }) }
        .onFailure { Log.w(TAG, "room picture not sent: ${it.javaClass.simpleName}") }.getOrDefault(RoomLookDelivery(RoomLookSent.NETWORK))
    s.sent(result, RoomLookCopy.clock(System.currentTimeMillis(), ZoneId.systemDefault(), DateFormat.is24HourFormat(this)))
  }

  private fun develop(jpeg: RoomLookPicture): Bitmap? {
    try {
      val bytes = jpeg.bytes() ?: return null
      return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inMutable = true })
    } finally {
      jpeg.wipe()
    }
  }

  private fun show(made: Bitmap?, s: RoomLookSession) {
    if (s.taken(made != null, SystemClock.elapsedRealtime())) picture = made else made?.eraseColor(Color.TRANSPARENT)
  }

  private fun wipe() {
    val shown = picture ?: return
    picture = null
    shown.eraseColor(Color.TRANSPARENT)
  }

  @Suppress("DEPRECATION") // Activity.getDisplay needs Android 11; the Portals run 9 and 10
  private fun turn(): Int = RoomLookTurn.picture(
      resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT, windowManager.defaultDisplay.rotation)

  private companion object {
    const val TAG = "HearthpaneRoomLook"
    const val TICK_MS = 100L
    const val CHECK_MS = 250L
    /** Never came to the front: gone rather than starting whenever it does. */
    const val FOCUS_MS = 5_000L
  }
}

private fun YuvFrame.wipe() {
  y.fill(0)
  u.fill(0)
  v.fill(0)
}
