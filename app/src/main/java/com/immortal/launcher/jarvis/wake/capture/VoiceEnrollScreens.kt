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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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

/**
 * Settings › Jarvis › *Teach Jarvis your voice*: the voices Jarvis knows (each with "Forget my voice"), whose voice
 * to teach, and the Siri-style flow — "Say “Hey Jarvis” — 1 of 5" with progress — that [VoiceEnrollController] drives.
 */
@Composable
internal fun VoiceEnrollScreen(
    ui: VoiceEnrollUi,
    choices: VoiceChoices,
    controller: VoiceEnrollController,
    onTrainingClips: () -> Unit,
    onClose: () -> Unit,
) {
  val p = LocalApprovedPalette.current
  val s = ui.state
  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
      horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      RoundIcon("chevronleft", "Back") { if (s.phase == EnrollPhase.HOME) onClose() else controller.cancel() }
      Text("Teach Jarvis your voice", color = p.text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold,
          maxLines = 1, modifier = Modifier.weight(1f))
    }
    Column(Modifier.widthIn(max = 720.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
      when (s.phase) {
        EnrollPhase.HOME -> VoiceHome(ui.people, choices, controller, onTrainingClips)
        EnrollPhase.LISTENING, EnrollPhase.CHECKING -> TakeBody(s)
        EnrollPhase.RETRY -> RetryBody(s, controller)
        EnrollPhase.SAVING -> Centered("Learning your voice…", "This takes a few seconds.")
        EnrollPhase.DONE -> DoneBody(s, controller)
        EnrollPhase.FAILED -> FailedBody(s, controller)
      }
    }
  }
}

@Composable
private fun VoiceHome(
    people: List<Pair<String, String>>,
    choices: VoiceChoices,
    controller: VoiceEnrollController,
    onTrainingClips: () -> Unit,
) {
  val p = LocalApprovedPalette.current
  var chosen by remember(choices) { mutableStateOf(choices.all.firstOrNull()) }
  Text("Say “Hey Jarvis” five times so Jarvis knows it's you, and wakes only for the people who live here. " +
      "Everyone in the household can teach their own voice.", color = p.text, fontSize = 24.sp, lineHeight = 32.sp)
  Point("lock", "Only a voice signature — numbers, not recordings — is kept, on this Portal. Nothing is uploaded.")
  Point("info", "Jarvis keeps learning a little each time it clearly hears you, and forgets at once if you ask.")
  if (people.isNotEmpty()) {
    Section("Voices Jarvis knows")
    people.forEach { (id, name) -> KnownVoice(id, name, isMe = id == choices.me?.id, controller) }
  }
  if (choices.all.size > 1) {
    Section("Whose voice?")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      choices.all.take(MAX_CHOICES).forEach { c ->
        Chip(if (c == choices.me) "Me" else c.name, selected = c == chosen) { chosen = c }
      }
    }
  }
  val who = chosen ?: return
  val enrolled = people.any { it.first == who.id }
  val mine = who == choices.me || who.name.isBlank()
  val label = when {
    enrolled -> if (mine) "Teach my voice again" else "Teach ${who.name}'s voice again"
    mine -> "Teach my voice"
    else -> "Teach ${who.name}'s voice"
  }
  ApprovedHomePillButton(label, onClick = { controller.start(who) })
  ApprovedHomeTextButton("Record training clips instead", onClick = onTrainingClips)
}

@Composable
private fun KnownVoice(id: String, name: String, isMe: Boolean, controller: VoiceEnrollController) {
  val p = LocalApprovedPalette.current
  var confirming by remember(id) { mutableStateOf(false) }
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    ApprovedHomeIcon("mic", Modifier.size(28.dp), tint = p.secondary)
    Text(name.ifBlank { "Owner" }, color = p.text, fontSize = 22.sp, modifier = Modifier.weight(1f))
    if (!confirming) {
      DangerButton(if (isMe) "Forget my voice" else "Forget this voice") { confirming = true }
    } else {
      ApprovedHomeTextButton("Keep") { confirming = false }
      DangerButton("Forget") { controller.forget(id); confirming = false }
    }
  }
}

@Composable
private fun TakeBody(s: VoiceEnrollState) {
  val p = LocalApprovedPalette.current
  val listening = s.phase == EnrollPhase.LISTENING
  Text(s.prompt, color = p.text, fontSize = 40.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
  Text(if (listening) "Listening… say it once, in your normal voice." else "Got it — checking…",
      color = p.secondary, fontSize = 22.sp, textAlign = TextAlign.Center)
  Box(Modifier.size(150.dp).clip(CircleShape).background(if (listening) p.error.copy(alpha = 0.18f) else p.surface),
      contentAlignment = Alignment.Center) {
    if (listening) {
      Box(Modifier.size(40.dp).clip(CircleShape).background(p.error).semantics { contentDescription = "Listening" })
    } else {
      ApprovedHomeIcon("mic", Modifier.size(56.dp), tint = p.secondary)
    }
  }
  Progress(s.progress, s.total)
}

@Composable
private fun RetryBody(s: VoiceEnrollState, controller: VoiceEnrollController) {
  val reason = s.retry ?: return
  Centered(reason.title, reason.hint)
  Progress(s.progress, s.total)
  Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    ApprovedHomeTextButton("Cancel", onClick = controller::cancel)
    ApprovedHomePillButton("Try again", onClick = controller::again)
  }
}

@Composable
private fun DoneBody(s: VoiceEnrollState, controller: VoiceEnrollController) {
  val name = s.speaker?.name.orEmpty()
  Centered(if (name.isBlank()) "Jarvis knows your voice" else "Jarvis knows $name's voice",
      "“Hey Jarvis” now wakes Jarvis only for voices it knows.")
  ApprovedHomePillButton("Done", onClick = controller::cancel)
}

@Composable
private fun FailedBody(s: VoiceEnrollState, controller: VoiceEnrollController) {
  Centered("That didn't work", "Your voice wasn't saved. Nothing changed — try again in a moment.")
  Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    ApprovedHomeTextButton("Close", onClick = controller::cancel)
    s.speaker?.let { who -> ApprovedHomePillButton("Try again", onClick = { controller.start(who) }) }
  }
}

/** One dot per take, filled as takes are accepted. */
@Composable
private fun Progress(done: Int, total: Int) {
  val p = LocalApprovedPalette.current
  Row(Modifier.semantics { contentDescription = "$done of $total done" },
      horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    repeat(total) { i ->
      Box(Modifier.size(18.dp).clip(CircleShape).background(if (i < done) p.accent else p.surface2))
    }
  }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
  val p = LocalApprovedPalette.current
  val shape = RoundedCornerShape(24.dp)
  Box(Modifier.heightIn(min = 48.dp).clip(shape).background(if (selected) p.accent.copy(alpha = 0.18f) else p.surface2)
      .tvFocusable(shape, ringColor = p.accent, onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
      contentAlignment = Alignment.Center) {
    Text(label, color = if (selected) p.accent else p.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
  }
}

@Composable
private fun Section(title: String) {
  val p = LocalApprovedPalette.current
  Text(title, color = p.secondary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun Point(icon: String, text: String) {
  val p = LocalApprovedPalette.current
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    ApprovedHomeIcon(icon, Modifier.size(28.dp), tint = p.secondary)
    Text(text, color = p.secondary, fontSize = 21.sp, lineHeight = 29.sp, modifier = Modifier.weight(1f))
  }
}

@Composable
private fun Centered(title: String, body: String) {
  val p = LocalApprovedPalette.current
  Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(title, color = p.text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    Text(body, color = p.secondary, fontSize = 22.sp, lineHeight = 30.sp, textAlign = TextAlign.Center)
  }
}

private const val MAX_CHOICES = 6
