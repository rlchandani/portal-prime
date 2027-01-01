/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.app.Activity
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.immortal.launcher.ui.theme.PortalPrimeTheme
import kotlinx.coroutines.delay

/**
 * Portal-to-Portal LAN intercom (one-way audio). One Portal
 * broadcasts its mic; another listens. No servers, no GMS — raw PCM over TCP on the
 * local network (see [LanAudio]), only between Portals holding the household key. Needs the mic permission, requested on first use.
 */
class IntercomActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent { PortalPrimeTheme(darkTheme = false) { IntercomScreen() } }
  }
}

@Composable
private fun IntercomScreen() {
  val activity = LocalContext.current as? Activity
  PopupScaffold(
      title = "Intercom",
      subtitle = "One-way audio between two Portals on the same Wi-Fi. No internet, no servers.",
      onBack = { activity?.finish() },
  ) {
    IntercomContent()
  }
}

/**
 * The intercom body, shared by the standalone [IntercomScreen] popup and the in-page Tools overlay.
 * Owns the [LanAudio] session and stops it when hidden, stopped or disposed.
 */
@Composable
internal fun IntercomContent() {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  val pageActive by rememberUpdatedState(LocalApprovedLauncherPageActive.current)
  val lan = remember { LanAudio() }

  var mode by remember { mutableStateOf(IntercomMode.IDLE) }
  var host by remember { mutableStateOf("") }
  var status by remember { mutableStateOf("") }
  /** Listening ended by itself: the button offers to start it again. */
  var listenAgain by remember { mutableStateOf(false) }
  var live by remember { mutableStateOf(true) }
  var session by remember { mutableStateOf(0) }
  var permissionSession by remember { mutableStateOf<Int?>(null) }
  val handler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
  val myIp = remember { localIp(context) }

  fun isActive() = live && pageActive && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
  fun stop(onPurpose: Boolean = true) {
    session++
    permissionSession = null
    lan.stop(onPurpose)
    listenAgain = false
    mode = IntercomMode.IDLE
    status = ""
  }
  fun leave() {
    val was = mode
    // Leaving reports more than once; the later ones must not wipe the reason.
    val said = status.takeIf { it == IntercomNight.BROADCAST_STOPPED || it == IntercomNight.LISTENING_STOPPED }
    stop(onPurpose = false)
    (IntercomNight.interrupted(was) ?: said)?.let { status = it }
    val closed = (context as? Activity)?.isFinishing == true
    if (was == IntercomMode.LISTENING && !closed && !PersonHere.left()) IntercomAsk.endSound.ring(context.applicationContext)
  }
  DisposableEffect(owner, lan) {
    live = true
    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) leave() }
    IntercomFrame.watch(observer) { if (isActive()) leave() }
    owner.lifecycle.addObserver(observer)
    if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) stop()
    onDispose {
      live = false
      IntercomFrame.unwatch(observer)
      owner.lifecycle.removeObserver(observer)
      stop()
    }
  }

  // Connection callbacks report startup only. Match Tools by checking the local engine
  // only while this exact foreground session is running; stop/replacement cancels observation.
  LaunchedEffect(owner, lan, mode, session, pageActive) {
    val request = session
    val wasBroadcast = mode == IntercomMode.BROADCAST
    if (!isActive() || (!wasBroadcast && mode != IntercomMode.LISTENING)) return@LaunchedEffect
    while (isActive() && request == session) {
      delay(500)
      if (isActive() && request == session && !lan.isActive) {
        val why = lan.ended?.text
        stop()
        listenAgain = !wasBroadcast
        status = why ?: if (wasBroadcast) "Broadcast ended. Start again when you're ready."
        else "Connection ended. Check the other Portal and try Listen again."
        if (!wasBroadcast) IntercomAsk.endSound.ring(context.applicationContext)
        break
      }
    }
  }

  fun householdOrExplain(): IntercomCredentials? = IntercomCredentials.load(context).also {
    if (it == null) {
      stop()
      status = IntercomCredentials.SETUP_MESSAGE
    }
  }

  fun beginBroadcast() {
    if (!isActive()) return
    val credentials = householdOrExplain() ?: return
    val request = ++session
    mode = IntercomMode.STARTING_BROADCAST
    status = "Starting…"
    lan.startBroadcast(credentials) { ok ->
      handler.post {
        if (isActive() && request == session) {
          if (ok && lan.isActive) {
            mode = IntercomMode.BROADCAST
            status = "Broadcasting this room's audio"
          } else {
            mode = IntercomMode.IDLE
            status = if (ok) "Broadcast ended. Start again when you're ready."
            else "Couldn't start — the broadcast port is in use"
          }
        }
      }
    }
  }

  val permLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
      androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
    val request = permissionSession
    permissionSession = null
    if (request != null && request == session && isActive()) {
      if (granted) beginBroadcast()
      else {
        mode = IntercomMode.IDLE
        status = "Microphone permission is needed to broadcast"
      }
    }
  }

  fun startBroadcast() {
    if (!isActive()) return
    householdOrExplain() ?: return
    val granted = android.content.pm.PackageManager.PERMISSION_GRANTED ==
        context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
    if (granted) beginBroadcast()
    else {
      // Permission waiting replaces any listener, just like the eventual broadcast.
      stop()
      permissionSession = ++session
      mode = IntercomMode.STARTING_BROADCAST
      status = "Allow microphone access to broadcast"
      permLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
    }
  }

  val broadcastBusy = mode == IntercomMode.BROADCAST || mode == IntercomMode.STARTING_BROADCAST
  val listenBusy = mode == IntercomMode.LISTENING || mode == IntercomMode.CONNECTING
  if (broadcastBusy || listenBusy) IntercomNightScreen()
  MicEndsUnseen({ mode == IntercomMode.BROADCAST || mode == IntercomMode.STARTING_BROADCAST }) { leave() }

    Column {
      // Grouped as in the approved mock: what this Portal sends, then listening to another room.
      ApprovedSettingsSectionLabel("This Portal")
      if (myIp.isNotBlank()) {
        Card {
          Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 26.dp),
              verticalAlignment = Alignment.CenterVertically) {
            Text("Address", color = IosLabel, fontSize = Sizes.rowTitle, modifier = Modifier.weight(1f))
            Text(myIp, color = IosSecondary, fontSize = Sizes.rowValue)
          }
        }
      }

      if (status.isNotBlank()) {
        Text(status, color = IosBlue, fontSize = Sizes.rowSub, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = SettingsSpacing.FOOTER_GAP_DP.dp))
      }
      SettingsCardGap()

      // Broadcast: this device's mic → the network.
      ActionButton(
          label = when (mode) {
            IntercomMode.BROADCAST -> "■ Stop broadcasting"
            IntercomMode.STARTING_BROADCAST -> "Cancel broadcast"
            else -> "🔊 Broadcast this room"
          },
          primary = !broadcastBusy,
      ) {
        if (broadcastBusy) stop() else startBroadcast()
      }

      // Listen (kitchen Portal): connect to the broadcasting Portal's address.
      SectionLabel("Listen to another room")
      Card {
        Column(modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
          OutlinedTextField(colors = iosTextFieldColors(), value = host, onValueChange = { host = it }, singleLine = true,
              label = { Text("Other Portal's address (e.g. 192.168.1.42)") },
              modifier = Modifier.fillMaxWidth())
          ActionButton(
              label = when (mode) {
                IntercomMode.LISTENING -> "■ Stop listening"
                IntercomMode.CONNECTING -> "Cancel connection"
                else -> if (listenAgain) "👂 Listen again" else "👂 Listen"
              },
              primary = !listenBusy,
          ) {
            if (listenBusy) stop()
            else if (host.isNotBlank() && isActive()) {
              val credentials = householdOrExplain() ?: return@ActionButton
              val request = ++session
              val address = host.trim()
              mode = IntercomMode.CONNECTING
              status = "Connecting…"
              listenAgain = false
              lan.startListening(address, credentials, onLink = { link ->
                handler.post {
                  if (isActive() && request == session) {
                    status = if (link == LanLink.BACK) "${link.text} Listening to $address" else link.text
                    IntercomLinkAlert.told(context, link)
                  }
                }
              }) { ok ->
                handler.post {
                  if (isActive() && request == session) {
                    val connected = ok && lan.isActive
                    status = when {
                      connected -> "Listening to $address"
                      ok -> "Connection ended. Check the other Portal and try Listen again."
                      else -> "Couldn't connect to $address"
                    }
                    mode = if (connected) IntercomMode.LISTENING else IntercomMode.IDLE
                  }
                }
              }
            }
          }
        }
      }
    }
}

@Composable
private fun ActionButton(label: String, primary: Boolean, onClick: () -> Unit) {
  Surface(
      color = if (primary) IosBlue else IosRed,
      shape = RoundedCornerShape(14.dp),
      modifier = Modifier.fillMaxWidth().heightIn(min = ActionButtonMinHeight)
          .tvFocusable(RoundedCornerShape(14.dp), focusScale = 1f) { onClick() },
  ) {
    Text(label, color = if (primary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onError,
        fontSize = Sizes.actionButton, fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().wrapContentHeight().padding(vertical = 14.dp))
  }
}

/** At least the 64 dp touch target; the same height as Night & Sleep's timer button. */
private val ActionButtonMinHeight = 68.dp

@Suppress("DEPRECATION")
private fun localIp(context: Context): String = runCatching {
  val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
  val ip = wm.connectionInfo.ipAddress
  if (ip == 0) "" else String.format("%d.%d.%d.%d",
      ip and 0xff, (ip shr 8) and 0xff, (ip shr 16) and 0xff, (ip shr 24) and 0xff)
}.getOrDefault("")
