/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ApprovedHomeIcon
import com.immortal.launcher.ApprovedHomePillButton
import com.immortal.launcher.ApprovedHomeTextButton
import com.immortal.launcher.tvFocusable
import com.immortal.launcher.ui.theme.LocalApprovedPalette

/** Routes the current [CaptureUi] phase to its screen, inside a shared scrollable, centred column. */
@Composable
internal fun WakeCaptureScreen(
    ui: CaptureUi,
    capturePath: String,
    controller: WakeCaptureController,
    onClose: () -> Unit,
) {
  val p = LocalApprovedPalette.current
  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
      horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      RoundIcon("chevronleft", "Back", onClose)
      Text("Teach Jarvis your voice", color = p.text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold,
          maxLines = 1, modifier = Modifier.weight(1f))
      if (ui.phase != Phase.CONSENT) {
        Text("${ui.completed} / ${ui.total}", color = p.secondary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
      }
    }
    Column(Modifier.widthIn(max = 720.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
      when (ui.phase) {
        Phase.CONSENT -> ConsentBody(capturePath, controller::giveConsent, onClose)
        Phase.READY, Phase.COUNTDOWN, Phase.RECORDING, Phase.REVIEW -> PromptBody(ui, controller)
        Phase.QUOTA_FULL -> MessageBody("Storage is full",
            "The 200 MB limit for recordings is reached. Copy the clips off, then delete them to record more.")
        Phase.DONE -> MessageBody("All done — thank you",
            "Your takes are saved on this Portal. Copy them off over USB, then delete them below.")
      }
      DeleteAllRow(ui.clipCount, controller)
      CapturePathNote(capturePath)
    }
  }
}

@Composable
private fun ConsentBody(capturePath: String, onAgree: () -> Unit, onClose: () -> Unit) {
  val p = LocalApprovedPalette.current
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Text("Record a few short takes of your own voice so Jarvis can learn to hear you across the room.",
        color = p.text, fontSize = 24.sp, lineHeight = 32.sp)
    ConsentPoint("mic", "Recording happens only while this screen is open — you'll see a red dot and a countdown.")
    ConsentPoint("lock", "Clips stay on this Portal and are never uploaded, synced or sent anywhere.")
    ConsentPoint("link", "You copy them off with a USB cable and can delete them all with one button.")
    ConsentPoint("info", "The room-sound take records whatever the room hears, including other people — ask them first.")
    Spacer(Modifier.size(4.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      ApprovedHomeTextButton("Not now", onClick = onClose)
      ApprovedHomePillButton("I agree — start", onClick = onAgree)
    }
  }
}

@Composable
private fun ConsentPoint(icon: String, text: String) {
  val p = LocalApprovedPalette.current
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    ApprovedHomeIcon(icon, Modifier.size(28.dp), tint = p.secondary)
    Text(text, color = p.secondary, fontSize = 21.sp, lineHeight = 29.sp, modifier = Modifier.weight(1f))
  }
}

@Composable
private fun PromptBody(ui: CaptureUi, controller: WakeCaptureController) {
  val p = LocalApprovedPalette.current
  val prompt = ui.prompt ?: return
  val say = if (prompt.phrase.isNotEmpty()) "Say “${prompt.phrase}”" else "Let the room be"
  Text(say, color = p.text, fontSize = 40.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
  Text(prompt.coaching, color = p.secondary, fontSize = 22.sp, lineHeight = 30.sp, textAlign = TextAlign.Center)

  Box(Modifier.size(150.dp).clip(CircleShape)
      .background(if (ui.phase == Phase.RECORDING) p.error.copy(alpha = 0.18f) else p.surface),
      contentAlignment = Alignment.Center) {
    when (ui.phase) {
      Phase.COUNTDOWN -> Text("${ui.countdown}", color = p.text, fontSize = 64.sp, fontWeight = FontWeight.Bold)
      Phase.RECORDING -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(p.error)
            .semantics { contentDescription = "Recording" })
        Text("Recording", color = p.error, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
      }
      else -> ApprovedHomeIcon("mic", Modifier.size(56.dp), tint = p.secondary)
    }
  }

  when (ui.phase) {
    Phase.READY -> Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      ApprovedHomeTextButton("Skip", onClick = controller::skipCurrent)
      ApprovedHomePillButton("Record", onClick = controller::recordCurrent)
    }
    Phase.REVIEW -> Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      ApprovedHomeTextButton("Redo", onClick = controller::redoTake)
      ApprovedHomePillButton("Keep", onClick = controller::keepTake)
    }
    else -> Text("…", color = p.secondary, fontSize = 22.sp) // counting down / recording: no action
  }
}

@Composable
private fun DeleteAllRow(clipCount: Int, controller: WakeCaptureController) {
  val p = LocalApprovedPalette.current
  if (clipCount <= 0) return
  var confirming by remember { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(p.divider))
    Text("$clipCount recording${if (clipCount == 1) "" else "s"} on this Portal",
        color = p.secondary, fontSize = 19.sp)
    if (!confirming) {
      DangerButton("Delete all recordings") { confirming = true }
    } else {
      Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ApprovedHomeTextButton("Cancel") { confirming = false }
        DangerButton("Delete everything") { controller.deleteAll(); confirming = false }
      }
    }
  }
}

@Composable
private fun DangerButton(label: String, onClick: () -> Unit) {
  val p = LocalApprovedPalette.current
  val shape = RoundedCornerShape(26.dp)
  Box(Modifier.heightIn(min = 52.dp).clip(shape).background(p.error.copy(alpha = 0.14f))
      .tvFocusable(shape, ringColor = p.error, onClick = onClick)
      .padding(horizontal = 22.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
    Text(label, color = p.error, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
  }
}

@Composable
private fun CapturePathNote(path: String) {
  val p = LocalApprovedPalette.current
  Text("Copy off over USB:\nadb pull $path", color = p.secondary.copy(alpha = 0.8f),
      fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center)
}

@Composable
private fun MessageBody(title: String, body: String) {
  val p = LocalApprovedPalette.current
  Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(title, color = p.text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    Text(body, color = p.secondary, fontSize = 22.sp, lineHeight = 30.sp, textAlign = TextAlign.Center)
  }
}

@Composable
internal fun WakeCaptureLocked(reason: WakeCaptureAccess.Reason, onClose: () -> Unit) {
  val (title, body) = when (reason) {
    WakeCaptureAccess.Reason.NOT_RECOGNISED ->
        "Only the owner can do this" to "Teaching Jarvis your voice is personal, so it opens only when Jarvis recognises you in front of this Portal."
    WakeCaptureAccess.Reason.GUEST -> "Not while guest mode is on" to "Turn guest mode off to record your own voice."
    WakeCaptureAccess.Reason.CHILD -> "Only grown-ups can do this" to "This records a grown-up's voice to train Jarvis."
    WakeCaptureAccess.Reason.TEEN -> "Only the owner can do this" to "Teaching Jarvis a voice is limited to the household's adults."
    WakeCaptureAccess.Reason.SEVERAL ->
        "Step up on your own" to "Jarvis needs to see just you to record your own voice. Try again when no one else is in view."
  }
  CenteredCard("lock", title, body, onClose)
}

@Composable
internal fun WakeCaptureUnavailable(onClose: () -> Unit) {
  CenteredCard("info", "Storage unavailable", "Recordings can't be saved right now. Try again shortly.", onClose)
}

@Composable
private fun CenteredCard(icon: String, title: String, body: String, onClose: () -> Unit) {
  val p = LocalApprovedPalette.current
  Column(Modifier.fillMaxSize().padding(28.dp)) {
    RoundIcon("chevronleft", "Back", onClose)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.widthIn(max = 560.dp)) {
        ApprovedHomeIcon(icon, Modifier.size(56.dp), tint = p.secondary)
        Text(title, color = p.text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(body, color = p.secondary, fontSize = 22.sp, lineHeight = 30.sp, textAlign = TextAlign.Center)
      }
    }
  }
}

@Composable
private fun RoundIcon(icon: String, label: String, onClick: () -> Unit) {
  val p = LocalApprovedPalette.current
  Box(Modifier.size(68.dp).clip(CircleShape).background(p.surface2)
      .tvFocusable(CircleShape, ringColor = p.accent, onClick = onClick)
      .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
    ApprovedHomeIcon(icon, Modifier.size(28.dp), tint = p.text)
  }
}
