/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The short "goal reached" celebration. Every Portal shows it when a kid's weekly total crosses
 * their goal (by a tick here, on another Portal, or a parent's OK); only the room where it
 * happened chimes, and never in quiet hours (the chime's window, shared with Call everyone).
 * Kids who reach it together are cheered one after the other ([CheerTurns]).
 */
internal object ChoresCelebration {
  private const val TAG = "HearthpaneChores"
  const val SHOW_MS = 6_000L

  /** All the banner draws, so it never looks a kid up again. [seq] tells one showing from the next. */
  data class Cheer(val seq: Long, val kid: String, val name: String, val avatar: String, val color: Int, val line: String)

  private val main by lazy { Handler(Looper.getMainLooper()) }
  private val turns = CheerTurns(
      later = { main.postDelayed(it, SHOW_MS) },
      cancel = { main.removeCallbacks(it) },
      live = { ChoreStore.state.value.liveKids.map { it.id }.toSet() })
  val cheer: StateFlow<Cheer?> get() = turns.cheer

  /** Pure: should this room chime for a celebration that came from [source]? */
  fun chimes(source: ChoreStore.Source, quietHours: Boolean): Boolean = source != ChoreStore.Source.PEER && !quietHours

  /** "Mia reached 20 ★ — Movie night!" */
  fun line(w: ChoreBoard.Week, name: String): String =
      if (w.reward.isBlank()) "$name reached ${w.goal} ★!" else "$name reached ${w.goal} ★ — ${w.reward}!"

  /** Pure: a cheer for every kid who reached their goal in this one change, in the board's order. */
  fun cheers(before: ChoreState, after: ChoreState, day: Int): List<Cheer> {
    val reached = ChoreBoard.goalsReached(before, after, day)
    if (reached.isEmpty()) return emptyList()
    val weeks = ChoreBoard.week(after, day).associateBy { it.kid }
    return reached.mapNotNull { id ->
      val kid = after.kids[id] ?: return@mapNotNull null
      val week = weeks[id] ?: return@mapNotNull null
      Cheer(seq = 0L, kid = id, name = kid.name, avatar = kid.avatar, color = kid.color, line = line(week, kid.name))
    }
  }

  fun onChanged(context: Context, before: ChoreState, after: ChoreState, source: ChoreStore.Source) {
    val reached = cheers(before, after, ChoreStore.today())
    if (reached.isEmpty()) return
    main.post { turns.join(reached, chimes(source, quiet(context))) { chime(context) } }
  }

  /** A tap on the banner showing [seq]: on to the next kid, or away after the last. */
  fun dismiss(seq: Long) { main.post { turns.tapped(seq) } }

  private fun chime(context: Context) {
    runCatching { ChimePlayer.playChime(context) }.onFailure { Log.w(TAG, "celebration chime failed", it) }
  }

  private fun quiet(context: Context): Boolean = runCatching {
    DinnerQuiet.isQuiet(ChimeConfig.load(context), ChoreStore.clock(), ChoreStore.zone())
  }.getOrDefault(true)
}

/**
 * Whose turn it is on the banner: each kid for [ChoresCelebration.SHOW_MS], with one chime at most until the banner is
 * gone. Used on one thread. [later] runs its argument when a turn is over, [cancel] takes that back, and [live] is the
 * kids there are now: one deleted while waiting is skipped.
 */
internal class CheerTurns(
    private val later: (Runnable) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val live: () -> Set<String>,
) {
  private val mutable = MutableStateFlow<ChoresCelebration.Cheer?>(null)
  val cheer: StateFlow<ChoresCelebration.Cheer?> = mutable.asStateFlow()
  private var waiting: List<ChoresCelebration.Cheer> = emptyList()
  private var lastSeq = 0L
  private var chimed = false
  private val turnOver = Runnable { next() }

  /** [reached] get their turns after those already waiting; [chime] is played only if this room [mayChime]. */
  fun join(reached: List<ChoresCelebration.Cheer>, mayChime: Boolean, chime: () -> Unit) {
    for (cheer in reached) add(cheer.copy(seq = ++lastSeq))
    if (mutable.value == null) next()
    if (!mayChime || chimed || mutable.value == null) return
    chimed = true
    chime()
  }

  /** A tap meant for a banner whose turn has just ended must not cost the next kid theirs. */
  fun tapped(seq: Long) {
    if (mutable.value?.seq == seq) next()
  }

  /** The same kid again (a tick taken back and made again) still has one turn, with the newest line. */
  private fun add(new: ChoresCelebration.Cheer) {
    if (mutable.value?.kid == new.kid) {
      show(new)
    } else if (waiting.any { it.kid == new.kid }) {
      waiting = waiting.map { if (it.kid == new.kid) new else it }
    } else {
      waiting = waiting + new
    }
  }

  private fun next() {
    val kids = live()
    val left = waiting.dropWhile { it.kid !in kids }
    waiting = left.drop(1)
    show(left.firstOrNull())
  }

  private fun show(cheer: ChoresCelebration.Cheer?) {
    cancel(turnOver)
    mutable.value = cheer
    if (cheer == null) chimed = false else later(turnOver)
  }
}

/** Home overlay for [ChoresCelebration]: a bouncing star banner that hides itself. A tap goes on to the next kid. */
@Composable
internal fun ChoresCelebrationBanner(modifier: Modifier = Modifier) {
  val cheer by ChoresCelebration.cheer.collectAsState()
  val c = cheer ?: return
  val pulse by rememberInfiniteTransition(label = "cheer").animateFloat(
      initialValue = 1f, targetValue = CHEER_PULSE,
      animationSpec = infiniteRepeatable(tween(CHEER_PULSE_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
  ApprovedHomeSurface(modifier.padding(bottom = 120.dp).tvFocusable(RoundedCornerShape(36.dp)) { ChoresCelebration.dismiss(c.seq) },
      radius = 36.dp) {
    Row(Modifier.padding(horizontal = 40.dp, vertical = 26.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(28.dp)) {
      ChoreKidAvatar(c.avatar, c.color, ChoreTokens.AvatarLarge)
      Column {
        Text("★ ★ ★", color = ChoreTokens.Star, fontSize = 40.sp, modifier = Modifier.scale(pulse))
        Text(c.line, color = ApprovedHomePalette.Text, fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold)
        Text("Goal reached. Well done!", color = ApprovedHomePalette.Secondary, fontSize = 24.sp, lineHeight = 32.sp)
      }
    }
  }
}

private const val CHEER_PULSE = 1.25f
private const val CHEER_PULSE_MS = 420
