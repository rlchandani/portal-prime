/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared "control from your phone" pairing UI + enable step, used by both the full
 * [RemotePairActivity] (Settings entry) and the home-header quick-connect modal. Keeping the
 * QR/PIN card in one place stops the two surfaces from drifting.
 */

/**
 * Turn the phone remote on and mint a fresh pairing PIN, returning `(url, pin)` for the QR/PIN
 * card. Enables the feature ([RemotePairing]), the accessibility service it needs
 * ([SettingsGuard.reconcileBarWatch]) and the agent that serves it; `url` is null off Wi-Fi.
 */
private fun enableRemoteAndMintPin(context: Context): Pair<String?, String?> {
  RemotePairing.setEnabled(context, true)
  SettingsGuard.reconcileBarWatch(context)
  // The nav buttons + touchpad route through the accessibility service; if an app update left it
  // enabled-but-unbound, force a rebind now so the remote isn't half-dead on connect.
  SettingsGuard.ensureBarWatchConnected(context)
  FleetAgentService.ensureRunning(context)
  // Address first: a new PIN retires the one on screen at once, and the lookup can take a moment.
  val ip = lanIp()
  val url = if (ip != null) "http://$ip:${FleetConfig.port(context)}/remote/ui" else null
  return url to RemotePairing.newPin()
}

/**
 * [enableRemoteAndMintPin] off the main thread: it writes secure settings and walks the network interfaces. With a [pass]
 * that no longer holds nothing is turned on and no code is made.
 */
internal suspend fun issueRemotePairing(context: Context, pass: KidsPass): Pair<String?, String?> {
  val app = context.applicationContext
  return withContext(Dispatchers.IO) { if (pass.holds(app)) enableRemoteAndMintPin(app) else null to null }
}

/** A fresh code for as long as this is composed, with the card's empty surface holding its place until it is ready. */
@Composable
internal fun RemotePairIssuedCard(showHeader: Boolean = true) {
  val context = LocalContext.current
  var given by remember { mutableStateOf(KidsPass.free(context)) }
  val pass = given?.takeIf { it.holds(context) }
  if (pass == null) { KidsPinCard { given = it }; return }
  val owner = LocalLifecycleOwner.current
  DisposableEffect(owner, pass) {
    val left = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && pass.asked) given = null }
    owner.lifecycle.addObserver(left)
    onDispose { owner.lifecycle.removeObserver(left) }
  }
  val issued by produceState<Pair<String?, String?>?>(null, pass) { value = issueRemotePairing(context, pass) }
  val current = issued
  if (current != null) RemotePairCard(current.first, current.second, pass, onPassEnded = { given = null }, showHeader = showHeader)
  else Surface(color = IosCard, shape = RoundedCornerShape(24.dp),
      modifier = Modifier.fillMaxWidth().heightIn(min = PAIR_CARD_HEIGHT)) {}
}

/** Kids mode is on: the code comes after the kids PIN. Its length is never shown. */
@Composable
private fun KidsPinCard(onPass: (KidsPass) -> Unit) {
  val context = LocalContext.current
  var pin by remember { mutableStateOf("") }
  var error by remember { mutableStateOf<String?>(null) }
  Surface(color = IosCard, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.padding(35.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
      Text("Kids mode is on", color = IosLabel, fontSize = 28.sp, fontWeight = FontWeight.Medium)
      Text("A paired phone can turn it off, so the code needs the kids PIN.", color = IosSecondary, fontSize = 24.sp, lineHeight = 36.sp)
      OutlinedTextField(pin, { typed -> pin = typed.filter(Char::isDigit).take(ControlCenterConfig.MAX_PIN); error = null },
          singleLine = true, colors = iosTextFieldColors(), textStyle = TextStyle(fontSize = 26.sp, color = IosLabel),
          visualTransformation = PasswordVisualTransformation(), placeholder = { Text("Kids PIN") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
          modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp))
      error?.let { Text(it, color = IosRed, fontSize = 22.sp, lineHeight = 32.sp) }
      TintedPill("Continue", enabled = pin.isNotEmpty()) {
        val (answer, pass) = KidsPass.with(context, pin)
        pin = ""
        error = if (pass == null) answer.entry.error else null
        pass?.let(onPass)
      }
    }
  }
}

/** About the height of a card with its QR code, so the dialog doesn't jump when the code arrives. */
private val PAIR_CARD_HEIGHT = 430.dp

/**
 * The scan-to-pair card: a QR (URL + `#pin=` so scanning auto-pairs) plus the manual code and
 * address. Shows a Wi-Fi hint when [url] is null.
 */
@Composable
internal fun RemotePairCard(
    url: String?,
    pin: String?,
    /** Checked again for every new code. */
    pass: KidsPass,
    onPassEnded: () -> Unit,
    modifier: Modifier = Modifier,
    // The home quick-connect modal already shows "Control from your phone" as the dialog title and
    // its own scan hint, so it hides this card's heading to avoid printing the same title twice.
    showHeader: Boolean = true,
) {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  var issued by remember(url, pin) { mutableStateOf(url to pin) }
  val displayedUrl = issued.first
  val displayedPin = issued.second
  var livePin by remember(displayedPin) {
    mutableStateOf(RemotePairing.displayPin(displayedPin)?.value)
  }
  val scope = rememberCoroutineScope()
  var issuing by remember { mutableStateOf(false) }
  /** The code on screen when a new one was asked for: it stays up until the new one replaces it. */
  var replacedPin by remember { mutableStateOf<String?>(null) }
  val reissue: () -> Unit = {
    if (!pass.holds(context)) onPassEnded()
    else if (!issuing) {
      issuing = true
      replacedPin = livePin
      scope.launch { try { issued = issueRemotePairing(context, pass) } finally { issuing = false; replacedPin = null } }
    }
  }
  LaunchedEffect(owner, displayedPin) {
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      try {
        RemotePairing.pinChanges.collectLatest {
          val active = RemotePairing.displayPin(displayedPin)
          livePin = active?.value
          if (active != null) {
            delay((active.expiresAt - System.currentTimeMillis()).coerceAtLeast(0L))
            livePin = null
          }
        }
      } finally {
        livePin = null
      }
    }
  }
  // Too many wrong codes: show the wait, then let the owner generate a fresh code (never a
  // permanent lockout, and never an automatic new code an attacker could keep burning).
  var cooldownSec by remember { mutableStateOf(0L) }
  LaunchedEffect(livePin) {
    var remaining = RemotePairing.pairingCooldownRemainingMs()
    if (remaining <= 0L) return@LaunchedEffect
    while (remaining > 0L) {
      cooldownSec = PairingThrottle.seconds(remaining)
      delay(minOf(remaining, COOLDOWN_TICK_MS))
      remaining = RemotePairing.pairingCooldownRemainingMs()
    }
    cooldownSec = 0L
  }
  fun photoAccessGranted() = listOf(Manifest.permission.READ_EXTERNAL_STORAGE,
      Manifest.permission.WRITE_EXTERNAL_STORAGE).all {
    context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
  }
  var photoAccess by remember { mutableStateOf(photoAccessGranted()) }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
    photoAccess = photoAccessGranted()
  }
  Surface(color = IosCard, shape = RoundedCornerShape(24.dp), modifier = modifier.fillMaxWidth()) {
    if (displayedUrl == null) {
      Column(Modifier.padding(35.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text("Connect your Portal to Wi-Fi to use the remote.", color = IosSecondary, fontSize = 24.sp)
        TintedPill("Check connection", onClick = reissue)
      }
    } else {
      Row(
          modifier = Modifier.fillMaxWidth().padding(35.dp),
          horizontalArrangement = Arrangement.spacedBy(50.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
          if (showHeader) {
            Text("Control from your phone", color = IosLabel, fontSize = 28.sp,
                fontWeight = FontWeight.Medium)
            Text("Scan with your phone camera, or open the address below on the same Wi-Fi.",
                color = IosSecondary, fontSize = 24.sp, lineHeight = 36.sp)
          }
          // The address is informational, not tappable (no focus on a 10-foot UI) — keep it neutral +
          // monospace so blue stays reserved strictly for controls (the one tappable colour).
          Text(displayedUrl, color = IosSecondary, fontSize = 24.sp, lineHeight = 36.sp,
              fontFamily = FontFamily.Monospace)
          if ((livePin ?: replacedPin) != null && cooldownSec == 0L) {
            Text("This code works once and expires after 5 minutes.",
                color = IosSecondary, fontSize = 22.sp, lineHeight = 32.sp)
          }
          TintedPill("Generate new code", enabled = cooldownSec == 0L, onClick = reissue)
          if (!photoAccess) {
            Text("To import photos from your phone, allow file access on this Portal.",
                color = IosSecondary, fontSize = 20.sp, lineHeight = 28.sp)
            TintedPill("Allow photo imports") {
              permission.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE,
                  Manifest.permission.WRITE_EXTERNAL_STORAGE))
            }
          }
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
          val current = livePin ?: replacedPin
          // A code shown during the cooldown couldn't be used yet, so the wait wins.
          if (current != null && cooldownSec == 0L) {
            val pairUrl = remember(displayedUrl, current) { "$displayedUrl#pin=$current" }
            // A replaced code gets a fresh bitmap state; never show an old QR beside new digits.
            key(pairUrl) {
              val qr by produceState<android.graphics.Bitmap?>(null, pairUrl) {
                value = withContext(Dispatchers.Default) { lanSetupQr(pairUrl, 400) }
              }
              qr?.let { image ->
                Surface(color = Color.White, shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.padding(top = 14.dp)) {
                  Image(bitmap = image.asImageBitmap(), contentDescription = "Remote pairing QR code",
                      modifier = Modifier.padding(12.dp).size(200.dp))
                }
              }
            }
            // The 6-digit code on one line. Earlier this clipped the LAST digit: softWrap=false defaults
            // overflow to Clip, and letterSpacing adds trailing space AFTER the last glyph, so the text
            // overran the half-width column's right edge. Fix: fill the column width and center, trim the
            // tracking, and set overflow=Visible so a glyph is never cut (the 50.dp row gap absorbs any
            // slight overrun on the narrow Mini without touching the QR).
            // Label the hero number (the manual path is "open URL -> enter this code"); the digits alone
            // were unlabeled. Monospace + 3-3 grouping reads as a code from across the room.
            Text("Or enter this code", color = IosSecondary, fontSize = 20.sp,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 18.dp))
            val grouped = if (current.length == 6) "${current.take(3)} ${current.drop(3)}" else current
            Text(grouped, color = IosLabel, fontSize = 60.sp, lineHeight = 72.sp,
                letterSpacing = 4.sp, fontWeight = FontWeight.Normal, fontFamily = FontFamily.Monospace,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Visible,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
          } else if (cooldownSec > 0L) {
            Text("Too many tries", color = IosLabel, fontSize = 32.sp, lineHeight = 42.sp,
                fontWeight = FontWeight.Medium)
            Text("Wait $cooldownSec s, then generate a new code.", color = IosSecondary,
                fontSize = 22.sp, lineHeight = 32.sp, modifier = Modifier.padding(top = 18.dp))
          } else {
            Text("Code no longer valid", color = IosLabel, fontSize = 32.sp, lineHeight = 42.sp,
                fontWeight = FontWeight.Medium)
            Text("Generate a new code to connect a phone.", color = IosSecondary,
                fontSize = 22.sp, lineHeight = 32.sp, modifier = Modifier.padding(top = 18.dp))
          }
        }
      }
    }
  }
}

/** The one secondary-action control for the pairing card: a compact tinted pill (accent @12%, rounded,
 * TV focus ring, disabled-aware). One tier for every secondary action so the card reads as a system, not
 * a mix of bare-text and pill buttons. */
@Composable
private fun TintedPill(label: String, enabled: Boolean = true, onClick: () -> Unit) {
  val shape = RoundedCornerShape(16.dp)
  Surface(
      color = if (enabled) IosBlue.copy(alpha = 0.12f) else Color.Transparent,
      shape = shape,
      modifier = Modifier.heightIn(min = 68.dp)
          .tvFocusable(shape, focusScale = 1f, ringColor = IosBlue, enabled = enabled) { if (enabled) onClick() },
  ) {
    Text(label, color = if (enabled) IosBlue else IosSecondary, fontSize = 22.sp,
        fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp))
  }
}

private const val COOLDOWN_TICK_MS = 1_000L

/**
 * Compact, centred "Done" for the pairing surfaces (modal + [RemotePairActivity]). A wrap-content
 * pill rather than a full-width bar, which looked heavy in the dialog. Ring focus for the remote.
 */
@Composable
fun PairDoneButton(modifier: Modifier = Modifier, onDone: () -> Unit) {
  Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Surface(
        color = IosBlue,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.heightIn(min = 68.dp).tvFocusable(RoundedCornerShape(16.dp), focusScale = 1f) { onDone() },
    ) {
      Text(
          "Done",
          color = androidx.compose.material3.MaterialTheme.colorScheme.onPrimary,
          fontSize = 24.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(horizontal = 44.dp, vertical = 18.dp),
      )
    }
  }
}
