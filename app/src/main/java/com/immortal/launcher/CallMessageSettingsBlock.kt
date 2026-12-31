/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Settings › Calls › Messages: how many are stored here, the space they use, and Delete all (tap twice). */
@Composable
internal fun CallMessagesSettingsBlock() {
  val context = LocalContext.current
  LaunchedEffect(Unit) { CallMessageStore.ensureLoadedOffMain(context) }
  val messages by CallMessageStore.messages.collectAsState()
  var bytes by remember { mutableLongStateOf(0L) }
  LaunchedEffect(messages) { bytes = withContext(Dispatchers.IO) { CallMessageStore.bytesUsed(context) } }
  val shown = remember(messages) { messages.mapTo(HashSet()) { it.id } }
  val ask = rememberDeleteAllAsk(shown, LocalApprovedLauncherPageActive.current)
  ForgetWhenStopped(ask)
  val refusal = rememberDeleteAllRefusal()
  Card {
    BoxWithConstraints(Modifier.fillMaxWidth().defaultMinSize(minHeight = Sizes.rowMinHeight).padding(horizontal = 28.dp, vertical = 22.dp),
        contentAlignment = Alignment.CenterStart) {
      // Measured with the longest words, so the button does not change its place when it asks.
      val place = deleteAllPlace(maxWidth, callPillWidth(DELETE_ALL_ASK, CallButtonSize.SM, icon = true), LocalDensity.current.fontScale)
      val text: @Composable (Modifier) -> Unit = {
        InfoText("Messages on this Portal", CallMessageCopy.storedLine(messages.size, bytes), refusal.text, it)
      }
      val button: @Composable () -> Unit = {
        val label = if (!ask.asks) "Delete all" else if (place == DeleteAllPlace.UNDER_SHORT) "Tap again" else DELETE_ALL_ASK
        CallPill(label, {
          ask.tap {
            val result = CallMessageStore.deleteAllShown(context, shown)
            if (result == DeleteAllResult.DONE) bytes = 0L
            refusal.show(result)
          }
        },
            icon = if (place == DeleteAllPlace.UNDER_SHORT) null else "trash",
            style = if (ask.asks) CallButtonStyle.BAD else CallButtonStyle.DEFAULT, size = CallButtonSize.SM,
            enabled = messages.isNotEmpty() || bytes > 0 || ask.asks, surface = callsSurface(),
            spoken = if (ask.asks) DELETE_ALL_ASK else label)
      }
      if (place == DeleteAllPlace.BESIDE) Row(verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(TEXT_GAP)) { text(Modifier.weight(1f)); button() }
      else Column(verticalArrangement = Arrangement.spacedBy(18.dp)) { text(Modifier.fillMaxWidth()); button() }
    }
  }
}

/** What came of "Delete all", and what the row says when nothing was deleted. */
internal enum class DeleteAllResult(val refusal: String?) {
  DONE(null),
  ARRIVING("A message is arriving. Try again in a moment."),
  CHANGED("The messages changed. Look again first.")
}

/** Why the last "Delete all" deleted nothing, for as long as the row says so. */
@Stable
internal class DeleteAllRefusal {
  var text by mutableStateOf<String?>(null)
    private set
  /** Counts the answers, so the same one given again stays for its full time. */
  var round by mutableIntStateOf(0)
    private set

  fun show(result: DeleteAllResult) { text = result.refusal; round++ }
  fun clear() { text = null }
}

/** The reason goes away by itself, after as long as a question stands. [wait] is for tests. */
@Composable
internal fun rememberDeleteAllRefusal(wait: suspend () -> Unit = { waitTapAgain() }): DeleteAllRefusal {
  val refusal = remember { DeleteAllRefusal() }
  LaunchedEffect(refusal.round) {
    if (refusal.text != null) {
      wait()
      refusal.clear()
    }
  }
  return refusal
}

/**
 * "Delete all" asks like "Delete" on one message, about exactly the messages [shown]: another one, or leaving the page
 * ([pageActive]: a launcher tab stays composed beside the open one), takes the question back.
 */
@Composable
internal fun rememberDeleteAllAsk(shown: Set<String>, pageActive: Boolean, wait: suspend () -> Unit = { waitTapAgain() }): DeleteAsk =
    rememberDeleteAsk(shown to pageActive, wait)

@Composable
private fun ForgetWhenStopped(ask: DeleteAsk) {
  val owner = LocalLifecycleOwner.current
  DisposableEffect(owner, ask) {
    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) ask.forget() }
    owner.lifecycle.addObserver(observer)
    onDispose { owner.lifecycle.removeObserver(observer) }
  }
}

/** Where "Delete all" goes: beside its text, under it, or under it with fewer words (the 322 dp column of the turned Mini). */
internal enum class DeleteAllPlace { BESIDE, UNDER, UNDER_SHORT }

/** [asking] is the button's width with its longest words; the text beside it needs more room as the letters grow. */
internal fun deleteAllPlace(row: Dp, asking: Dp, fontScale: Float): DeleteAllPlace = when {
  row - asking - TEXT_GAP >= TEXT_MIN * fontScale -> DeleteAllPlace.BESIDE
  row >= asking -> DeleteAllPlace.UNDER
  else -> DeleteAllPlace.UNDER_SHORT
}

@Composable
private fun InfoText(title: String, help: String, refusal: String?, modifier: Modifier) {
  Column(modifier) {
    Text(title, color = IosLabel, fontSize = Sizes.rowTitle, lineHeight = 34.sp)
    // A live region only while it says why: read out once when it comes, and the usual line is not when it returns.
    val spoken = if (refusal != null) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
    Text(refusal ?: help, color = IosSecondary, fontSize = Sizes.rowSub, lineHeight = 28.sp, modifier = spoken.padding(top = 8.dp))
  }
}

private const val DELETE_ALL_ASK = "Tap again to delete all"
private val TEXT_GAP = 24.dp
/** Room for "Messages on this Portal" on two lines. */
private val TEXT_MIN = 240.dp
