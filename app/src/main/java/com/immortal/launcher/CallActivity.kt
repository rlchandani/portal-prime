/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.Manifest
import com.immortal.launcher.ui.theme.ProvideHearthpaneTouchTargets
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * The call screen: outgoing, incoming (over anything, the photo frame included), drop-in banner,
 * in call and ended. It owns the capture lifecycle rules from the camera spike and the privacy
 * rules from the feasibility doc:
 * - media may open only while this screen is started, with the screen awake;
 * - leaving it (Back, Home, another app, screen off) ends the call and closes camera and mic now;
 * - a ringing alarm over it only pauses the camera ([CallUnderWaking]).
 */
class CallActivity : ComponentActivity() {
  private val motion = mutableStateOf(false)
  /** Bumped when Android says memory is low, so the screen can say why the picture got lighter. */
  private val lowMemory = mutableIntStateOf(0)
  private var resumed = false
  private var stopped = false
  /** Since the page was last started. */
  private var hasBeenInFront = false
  private val screen = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      // Under an alarm, or just before its page comes, the lit screen is the alarm's and not this page's.
      val page = CallScreenOff.Page.of(stopped, resumed, hasBeenInFront)
      if (CallScreenOff.endsCall(intent.action, getSystemService(PowerManager::class.java)?.isInteractive, page,
              waking = ScreenOwner.interrupting() != null, answered = Calling.state.value.call?.phase?.beforeAnswer == false)) {
        endIfActive("screen off")
        return
      }
      if (intent.action == Intent.ACTION_SCREEN_OFF) Log.i(TAG, "late screen-off ignored, the screen is on")
      updateMotion()
      reportShown()
    }
  }
  private val watch = CallScreenWatch(
      listen = { registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }) },
      drop = { runCatching { unregisterReceiver(screen) }.onFailure { Log.w(TAG, "screen listener not removed", it) } })

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    }
    @Suppress("DEPRECATION")
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
    applyToolsDisplayBars(this)
    setContent {
      ProvideHearthpaneTouchTargets {
        CallApp(motion = motion.value, lowMemory = lowMemory.intValue, onClose = ::finish,
            onNeedPermissions = ::requestCallPermissions)
      }
    }
    window.setBackgroundDrawable(null)
    // Ended under an alarm: as when it stops without a call, nothing old may be waiting here later.
    lifecycleScope.launch { Calling.state.collect { if (stopped && it.call == null && !isFinishing) finish() } }
  }

  override fun onStart() {
    super.onStart()
    stopped = false
    hasBeenInFront = false
    CallUnderWaking.callPageShown()
    CallMediaHub.foreground(true)
    Calling.dispatch(CallEvent.Covered(false))
    watch.pageStarted()
  }

  override fun onResume() {
    super.onResume()
    resumed = true
    hasBeenInFront = true
    CallUnderWaking.callPageShown()
    applyToolsDisplayBars(this)
    updateMotion()
    reportShown()
  }

  /** Tells the call machine the screen is really in view, so a drop-in's countdown starts now (not at the ring). */
  private fun reportShown() {
    if (resumed && getSystemService(android.os.PowerManager::class.java)?.isInteractive != false)
      Calling.dispatch(CallEvent.Shown(Calling.now()))
  }

  override fun onUserLeaveHint() {
    super.onUserLeaveHint()
    CallUnderWaking.callPageLeft()
  }

  override fun onPause() {
    resumed = false
    updateMotion()
    super.onPause()
  }

  override fun onStop() {
    CallMediaHub.foreground(false)
    stopped = true
    // A finishing screen (the last call's ended card closing) can stop after the next call's screen
    // has started: it must not end that new call. Leaving a live call (Home, another app) still does.
    var covered = false
    if (!isChangingConfigurations && !isFinishing) {
      covered = CallUnderWaking.keeps(Calling.state.value.call)
      if (covered) Calling.dispatch(CallEvent.Covered(true)) else endIfActive("left the call screen")
    }
    watch.pageStopped(covered)
    if (Calling.state.value.call == null) finish()
    super.onStop()
  }

  override fun onDestroy() {
    watch.end()
    super.onDestroy()
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    @Suppress("DEPRECATION")
    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && Calling.state.value.call != null) {
      CallMediaHub.degrade()
      lowMemory.intValue++
    }
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != PERMISSION_REQUEST) return
    val call = Calling.state.value.call ?: return
    val camera = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    if (!mic) { Calling.dispatch(CallEvent.MediaFailed(call.id, CallEndReason.NO_PERMISSION, Calling.now())); return }
    val wantedCamera = call.cameraOn || call.cameraIssue == CameraIssue.PERMISSION
    when {
      !wantedCamera -> Unit
      !camera -> Calling.dispatch(CallEvent.CameraProblem(CameraIssue.PERMISSION))
      call.cameraOn -> CallMediaHub.camera(true)
      else -> Calling.toggleCamera()
    }
  }

  private fun requestCallPermissions(camera: Boolean) {
    val wanted = buildList {
      add(Manifest.permission.RECORD_AUDIO)
      if (camera) add(Manifest.permission.CAMERA)
    }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), PERMISSION_REQUEST)
  }

  private fun endIfActive(why: String) {
    if (Calling.state.value.call == null) return
    Log.i(TAG, "ending call: $why")
    Calling.left()
  }

  private fun updateMotion() {
    val interactive = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false
    motion.value = resumed && interactive
  }

  companion object {
    private const val TAG = "HearthpaneCalling"
    private const val PERMISSION_REQUEST = 7301

    fun open(context: Context) {
      runCatching {
        context.startActivity(Intent(context, CallActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
      }.onFailure { Log.w(TAG, "call screen could not open", it) }
    }
  }
}
