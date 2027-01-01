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
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * "Leave a message" (record → review → send) and message playback. Not exported. The camera and
 * mic open only while this screen is started; leaving it (Back, Home, screen off) discards the
 * take and closes everything. Measurement builds accept [EXTRA_TEST_FRAMES] (generated frames, no
 * audio) and [EXTRA_AUTO] (record 5 s, then send) for night tests; normal builds ignore both.
 */
class CallMessageActivity : ComponentActivity() {
  private var composer: CallMessageComposer? = null
  /** Held in the store until this screen is gone. */
  private var playingId: String? = null
  private val quiet = CallMessageQuiet { LowerOthers.pausing(applicationContext) }
  private val screen = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      val interactive = getSystemService(PowerManager::class.java)?.isInteractive
      if (!CallScreenOff.endsMessage(intent.action, interactive, making = composer != null)) return
      closeComposer() // now, not when Android gets round to stopping a page on a lit screen
      finish()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    applyToolsDisplayBars(this)
    val msgId = intent.getStringExtra(EXTRA_MESSAGE)
    if (msgId != null) {
      // Before it counts as watched: a new message arriving now must not take its place.
      CallMessageStore.openPlaying(msgId)
      playingId = msgId
      // Playback open: the message store's first-open load (index read + prune + file sweep) must not block the UI
      // thread. Show the neutral video background, load off-main via the same helper every sibling screen uses, then
      // compose the player. (The compose/record branch below also loads the store off-main, after composing — safe
      // because the composer and peer resolution don't depend on it and the camera-permission flow stays synchronous.)
      setContent { ProvideHearthpaneTouchTargets { Box(Modifier.fillMaxSize().background(CallColors.VideoBg)) {} } }
      lifecycleScope.launch {
        CallMessageStore.ensureLoadedOffMain(this@CallMessageActivity)
        // First: it waits for a message that is just being stored, so one that went for it isn't found below.
        CallMessageStore.markSeen(this@CallMessageActivity, msgId)
        val m = CallMessageStore.messages.value.firstOrNull { it.id == msgId } ?: run { finish(); return@launch }
        setContent { ProvideHearthpaneTouchTargets { Box(Modifier.fillMaxSize().background(CallColors.VideoBg)) { CallMessagePlayScreen(m, onClose = ::finish) } } }
      }
      return
    }
    // Peer resolution reads in-memory stores only (CallingStore/CallPhoneMailbox), so it needs no disk load first;
    // the heavy message-store load is moved off-main below, after composing.
    val peer = intent.getStringExtra(EXTRA_PEER)?.let(CallMessages::recipient)
    if (peer == null || !CallMessages.canSend(peer)) { Log.w(TAG, "no deliverable recipient"); finish(); return }
    val test = BuildConfig.PORTAL_CALL_LOOPBACK && intent.getBooleanExtra(EXTRA_TEST_FRAMES, false)
    val auto = test && intent.getBooleanExtra(EXTRA_AUTO, false)
    // No message is being composed yet, so anything in the sender's temp directory is a leftover. Kept on the main
    // thread deliberately: it's a listing of a normally-empty outDir, and it must provably precede any recorded take
    // (the auto/loopback path records immediately) — a background sweep could delete an in-progress take.
    CallMessageStore.sweepOutgoing(this)
    if (!test) askForMedia()
    val callId = intent.getStringExtra(EXTRA_CALL)?.takeIf(CallWire::isCallId)
    val c = CallMessageComposer(this, peer, test, onFinish = ::finish, callId = callId)
    composer = c
    setContent { ProvideHearthpaneTouchTargets { Box(Modifier.fillMaxSize().background(CallColors.VideoBg)) { CallMessageComposeScreen(c, auto) } } }
    // The heavy store load (index read + prune + message-dir sweep) isn't needed by the composer or peer resolution,
    // and the save paths (keepSent/receive) call ensureLoaded themselves, so move it off the main thread AFTER
    // composing. askForMedia() + composer construction stay synchronous and in order, so the permission flow is unchanged.
    lifecycleScope.launch { CallMessageStore.ensureLoadedOffMain(this@CallMessageActivity) }
  }

  override fun onStart() {
    super.onStart()
    quiet.pageStarted()
    registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF))
  }

  override fun onResume() {
    super.onResume()
    applyToolsDisplayBars(this)
  }

  override fun onStop() {
    quiet.pageStopped()
    runCatching { unregisterReceiver(screen) }
    // Privacy: off screen means nothing is kept, camera and mic close now.
    if (!isChangingConfigurations) { closeComposer(); finish() }
    super.onStop()
  }

  private fun closeComposer() {
    composer?.release()
    composer = null
  }

  override fun onDestroy() {
    playingId?.let(CallMessageStore::closePlaying)
    playingId = null
    closeComposer()
    super.onDestroy()
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode == PERMISSIONS && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
      composer?.let { if (it.state.cameraOn) it.recorder.camera(true) }
    }
  }

  private fun askForMedia() {
    val missing = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), PERMISSIONS)
  }

  companion object {
    private const val TAG = "HearthpaneCallMsg"
    private const val PERMISSIONS = 7311
    const val EXTRA_PEER = "peer"
    const val EXTRA_MESSAGE = "message"
    /** The unanswered call a message is left after (links it to that missed call on the other Portal). */
    const val EXTRA_CALL = "call"
    const val EXTRA_TEST_FRAMES = "testFrames"
    const val EXTRA_AUTO = "auto"
  }
}

/** Entry points for the rest of Calling (ended screen, Calls app, Home widget, probes). */
internal object CallMessages {
  /**
   * A message can go to a Portal in this home whose address we heard, or (phase 2b) to a paired
   * phone this Portal knows: it waits here until Portal Toolkit collects it.
   */
  fun canSend(peer: CallPeer?): Boolean = peer != null &&
      (if (CallPhoneId.isPhone(peer.id)) CallPhoneMailbox.phone(peer.id) != null else peer.host != null && peer.port in 1..65535)

  fun canSend(contact: CallContact): Boolean = canSend(recipient(contact.deviceId))

  /** The Portal (from its hello) or the phone (from its polls) a message would go to. */
  fun recipient(id: String): CallPeer? = CallingStore.peers.value.firstOrNull { it.id == id }
      ?: CallPhoneMailbox.phone(id)?.let { CallPeer(it.id, it.name, it.seenMs) }

  fun compose(context: Context, peer: CallContact, testFrames: Boolean = false, auto: Boolean = false, callId: String? = null) {
    runCatching {
      context.startActivity(Intent(context, CallMessageActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          .putExtra(CallMessageActivity.EXTRA_PEER, peer.deviceId)
          .apply { callId?.let { putExtra(CallMessageActivity.EXTRA_CALL, it) } }
          .apply { if (BuildConfig.PORTAL_CALL_LOOPBACK && testFrames) { putExtra(CallMessageActivity.EXTRA_TEST_FRAMES, true); putExtra(CallMessageActivity.EXTRA_AUTO, auto) } })
    }
  }

  fun play(context: Context, id: String) {
    runCatching {
      context.startActivity(Intent(context, CallMessageActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          .putExtra(CallMessageActivity.EXTRA_MESSAGE, id))
    }
  }
}
