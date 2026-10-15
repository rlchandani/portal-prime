/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.immortal.launcher.ui.theme.PortalPrimeTheme
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bedtime story tile — public-domain children's stories ([Stories]) shown in big, calm
 * text and read aloud through Android's built-in TextToSpeech, so the Portal's screen +
 * speaker work together in a child's room. No downloads, no network.
 */
class BedtimeStoryActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    setContent { PortalPrimeTheme(darkTheme = true) { BedtimeScreen() } }
  }
}

/** Standalone activity host: a dark floating card over a scrim. Tap the scrim / Back to exit. */
@Composable
private fun BedtimeScreen() {
  val activity = LocalContext.current as? android.app.Activity
  val cfg = androidx.compose.ui.platform.LocalConfiguration.current
  val cardWidth = (cfg.screenWidthDp * 0.66f).dp.coerceAtMost(760.dp)
  val cardMaxHeight = (cfg.screenHeightDp * 0.82f).dp
  Box(
      modifier = Modifier.fillMaxSize().background(Color(0xCC000000))
          .dismissScrim("Close") { activity?.finish() },
      contentAlignment = Alignment.Center,
  ) {
    Surface(
        color = Color(0xFF0E0E1A),
        shape = RoundedCornerShape(28.dp),
        // Compact: two-thirds of 800 dp is too narrow for the reader, so fill the width less a margin.
        modifier = (if (currentLayoutClass().compact) compactDialogFrame(maxWidthDp = 760, maxHeightDp = cardMaxHeight.value.toInt())
            else Modifier.width(cardWidth).heightIn(max = cardMaxHeight))
            .blockScrimTaps(),
    ) {
      BedtimeContent(onExit = { activity?.finish() })
    }
  }
}

/**
 * The bedtime picker + reader, shared by the standalone [BedtimeScreen] and the in-page Tools
 * overlay. Owns the TTS engine (stopped when hidden, shut down on dispose). The caller supplies
 * the dark card frame. [onExit] is called by Back when at the picker (top) level.
 */
@Composable
internal fun BedtimeContent(onExit: () -> Unit) {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  var selected by remember { mutableStateOf<Stories.Story?>(null) }
  var speaking by remember { mutableStateOf(false) }
  var narrationReady by remember { mutableStateOf(false) }
  var narrationMessage by remember { mutableStateOf<String?>("Preparing narration…") }
  val active = remember { AtomicBoolean(true) }
  val main = remember { Handler(Looper.getMainLooper()) }

  val tts = remember {
    var engine: TextToSpeech? = null
    engine = TextToSpeech(context.applicationContext) { status ->
      main.post {
        if (active.get()) {
          val current = engine
          narrationMessage = if (status == TextToSpeech.SUCCESS && current != null)
              configureStoryNarrationLanguage(current::setLanguage)
            else "Narration is unavailable. You can still read the story."
          narrationReady = narrationMessage == null
        }
      }
    }
    engine
  }
  DisposableEffect(tts) {
    onDispose {
      active.set(false)
      main.removeCallbacksAndMessages(null)
      runCatching { tts?.stop(); tts?.shutdown() }
    }
  }
  DisposableEffect(owner, tts) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_STOP) {
        runCatching { tts?.stop() }
        speaking = false
      }
    }
    owner.lifecycle.addObserver(observer)
    onDispose {
      owner.lifecycle.removeObserver(observer)
      runCatching { tts?.stop() }
    }
  }

  fun readAloud(story: Stories.Story) {
    if (!narrationReady) return
    val result = runCatching {
      val current = tts ?: return@runCatching TextToSpeech.ERROR
      current.stop()
      val text = story.title + ". " + story.paragraphs.joinToString(" ")
      if (current.setSpeechRate(0.85f) == TextToSpeech.ERROR) TextToSpeech.ERROR
      else current.speak(text, TextToSpeech.QUEUE_FLUSH, null, "story")
    }.getOrDefault(TextToSpeech.ERROR)
    speaking = result == TextToSpeech.SUCCESS
    narrationMessage = if (speaking) null else "Narration couldn't start. You can still read the story."
  }

  val story = selected
  if (story == null) {
    // At the picker, Back exits the whole screen.
    BackHandler { runCatching { tts?.stop() }; onExit() }
    Column(
        modifier = Modifier.fillMaxWidth().padding(28.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Text("🌙 Bedtime stories", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
      Stories.ALL.forEach { s ->
        Surface(color = Color(0x18FFFFFF), shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().tvFocusableRow { selected = s; readAloud(s) }) {
          Row(modifier = Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(s.emoji, fontSize = 30.sp, modifier = Modifier.padding(end = 14.dp))
            Text(s.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
          }
        }
      }
    }
  } else {
    // In the reader, Back returns to the picker (not out of the screen).
    BackHandler { runCatching { tts?.stop() }; speaking = false; selected = null }
    Column(
        modifier = Modifier.fillMaxWidth().padding(32.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
      Text("${story.emoji}  ${story.title}", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
      narrationMessage?.let { Text(it, color = Color(0xFFEDEDED), fontSize = 18.sp, lineHeight = 26.sp) }
      story.paragraphs.forEach { p ->
        Text(p, color = Color(0xFFEDEDED), fontSize = 23.sp, lineHeight = 34.sp)
      }
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        StoryButton(if (speaking) "Stop" else "Read aloud", Color(0xFF512DA8), Modifier.fillMaxWidth(), enabled = narrationReady) {
          if (speaking) { runCatching { tts?.stop() }; speaking = false } else readAloud(story)
        }
      }
    }
  }
}

@Composable
private fun StoryButton(label: String, color: Color, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
  Surface(color = color, shape = RoundedCornerShape(14.dp),
      modifier = modifier.tvFocusableRow(enabled = enabled) { onClick() }) {
    Text(label, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 16.dp).fillMaxWidth())
  }
}
