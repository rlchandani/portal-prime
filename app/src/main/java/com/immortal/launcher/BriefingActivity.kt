/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.immortal.launcher.ui.theme.PortalPrimeTheme
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The full-screen morning briefing. Opened from the Good morning card on Home, or by
 * [BriefingLauncher.afterWake] when the alarm / sunrise light is turned off. All data loads off
 * the main thread; the first frame is just the greeting.
 */
class BriefingActivity : ComponentActivity() {
  private lateinit var opening: BriefingOpening

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    opening = ViewModelProvider(this, BriefingKeptFactory(applicationContext, intent.getStringExtra(EXTRA_PERSON),
        openedAtMs = savedInstanceState?.getLong(STATE_OPENED_AT, 0L)?.takeIf { it > 0L } ?: SystemClock.elapsedRealtime(),
        spoken = savedInstanceState?.getBoolean(STATE_SPOKEN) == true))[BriefingKept::class.java].opening
    // It can follow the alarm over the lock screen.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) { setShowWhenLocked(true); setTurnScreenOn(true) }
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    // Not through composition: the reading must end even when no frame is being drawn.
    lifecycleScope.launch { delay(opening.leftMs(BriefingPersonalPolicy.PRIVATE_HOLD_MS)); opening.endHold() }
    lifecycleScope.launch { combine(GuestMode.state, WhosThere.state, opening.holdOver) { _, _, _ -> }.collect { opening.recheck() } }
    setContent {
      PortalPrimeTheme(darkTheme = false) {
        BackHandler(onBack = ::dismiss)
        BriefingHost(personId = intent.getStringExtra(EXTRA_PERSON), onDismiss = ::dismiss, opening = opening)
      }
    }
  }

  override fun onStop() {
    // Leaving the card (Home, another app, screen off) ends the reading too; turning the Portal doesn't.
    opening.pageStopped(turning = isChangingConfigurations && !isFinishing)
    super.onStop()
  }

  /** For a page Android ended behind another app; over a turn [BriefingKept] itself stays. */
  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putLong(STATE_OPENED_AT, opening.openedAtMs)
    outState.putBoolean(STATE_SPOKEN, opening.spoken)
  }

  private fun dismiss() {
    opening.end()
    val now = System.currentTimeMillis()
    BriefingDayMarks.markDismissed(this, BriefingPolicy.localDay(now, TimeZone.getDefault()))
    finish()
  }

  companion object {
    /** Who's there? person id: the briefing is theirs while their Home is showing ([BriefingPersonalPolicy]). */
    private const val EXTRA_PERSON = "person"
    private const val STATE_OPENED_AT = "opened_at"
    private const val STATE_SPOKEN = "spoken"

    fun open(context: Context, personId: String? = null) {
      runCatching {
        context.startActivity(Intent(context, BriefingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { personId?.let { putExtra(EXTRA_PERSON, it) } })
      }.onFailure { Log.w("ImmortalBriefing", "briefing could not open", it) }
    }
  }
}

/** Keeps the [opening], and so the voice, while a turned Portal builds the page again. Gone when the page is closed. */
private class BriefingKept(val opening: BriefingOpening) : ViewModel() {
  override fun onCleared() = opening.end()
}

private class BriefingKeptFactory(private val app: Context, private val personId: String?, private val openedAtMs: Long,
    private val spoken: Boolean) : ViewModelProvider.Factory {
  @Suppress("UNCHECKED_CAST")
  override fun <T : ViewModel> create(modelClass: Class<T>): T =
      BriefingKept(BriefingOpening(openedAtMs, spoken, SystemClock::elapsedRealtime, ::audienceNow, ::read)) as T

  private fun audienceNow(holdOver: Boolean): BriefingAudience {
    val ui = WhosThere.state.value
    val owner = personId?.let { BriefingPersonalPolicy.owner(ui, it) }
    return BriefingAudience(GuestMode.isOn(), owner?.id,
        privateShown = owner != null && !BriefingPersonalPolicy.hidePrivate(ui, holdOver))
  }

  private fun read(text: String): () -> Unit {
    Log.i("ImmortalBriefing", "reading begins")
    val silence = ChimePlayer.speakInChimeVoice(app, text)
    return { Log.i("ImmortalBriefing", "reading let go"); silence() }
  }
}

/** Refresh the clock line and timers while the card is open. */
private const val TICK_MS = 30_000L
/** Read aloud once both slow sources answered, or after this long with whatever arrived. */
private const val SPEAK_WAIT_MS = 12_000L
/** The card closes by itself so the screen doesn't stay on all morning. */
private const val AUTO_CLOSE_MS = 10 * 60_000L

@androidx.compose.runtime.Composable
private fun BriefingHost(personId: String?, onDismiss: () -> Unit, opening: BriefingOpening) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var inputs by remember { mutableStateOf<BriefingInputs?>(null) }
  val personal = rememberBriefingPersonal(personId, opening.holdOver)
  var speakTimedOut by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    inputs = withContext(Dispatchers.IO) { BriefingLoader.local(context, System.currentTimeMillis()) }
    launch {
      val weather = withContext(Dispatchers.IO) { BriefingLoader.weather(context) }
      inputs = inputs?.copy(weather = BriefingPart.Ready(weather))
    }
    launch {
      val events = withContext(Dispatchers.IO) { BriefingLoader.events(context, System.currentTimeMillis()) }
      inputs = inputs?.withCalendar(events)
    }
    // A reminder given to somebody, made private, done or put off while the page is open leaves it at once.
    launch { BriefingLoader.due(context).collect { due -> inputs = inputs?.copy(due = due) } }
    launch { delay(SPEAK_WAIT_MS); speakTimedOut = true }
    launch { delay(opening.leftMs(AUTO_CLOSE_MS)); onDismiss() }
    while (true) {
      delay(TICK_MS)
      inputs = inputs?.copy(nowMs = System.currentTimeMillis())
    }
  }
  // Guest mode turned on or off (or running out) while the briefing is open changes it at once.
  val guests by GuestMode.state.collectAsState()
  val forGuests = remember(inputs, guests) { GuestMode.isOn() }
  val briefing = remember(inputs, personal, forGuests) {
    inputs?.copy(personal = personal)?.forGuests { forGuests }?.let(BriefingBuilder::build)
  }
  LaunchedEffect(briefing?.complete, speakTimedOut) {
    val text = briefing?.spoken ?: return@LaunchedEffect
    if (opening.spoken || !(briefing.complete || speakTimedOut)) return@LaunchedEffect
    // What these words were allowed to hold when they were built, not what is allowed by now.
    val mine = personal.takeIf { !forGuests }
    opening.readOnce(text, BriefingAudience(forGuests, personId.takeIf { mine != null }, privateShown = mine != null && !mine.hidePrivate))
  }
  BriefingScreen(briefing, onDismiss)
}

/**
 * The personal part, live: null (the household briefing) unless Who's there? still shows [personId]'s Home.
 * Their events load once; their reminders come from the reminders store; private items follow
 * [BriefingPersonalPolicy.hidePrivate], re-checked on every Who's there? change and when the hold ends.
 */
@androidx.compose.runtime.Composable
private fun rememberBriefingPersonal(personId: String?, hold: StateFlow<Boolean>): BriefingPersonalInputs? {
  if (personId == null) return null
  val context = androidx.compose.ui.platform.LocalContext.current
  val ui by WhosThere.state.collectAsState()
  val holdOver by hold.collectAsState()
  val owner = BriefingPersonalPolicy.owner(ui, personId) ?: return null
  var day by remember(owner.id) { mutableStateOf<DayData?>(null) }
  var reminders by remember(owner.id) { mutableStateOf(emptyList<String>()) }
  var interests by remember(owner.id) { mutableStateOf(emptyList<String>()) }
  // Jarvis personalization (off by default): "Your teams / Your markets", only for this adult, alone.
  // Read again once they are known to be alone: until then nothing of theirs is given out.
  LaunchedEffect(owner.id, (ui.view as? WhosThereView.Personal)?.othersNear) {
    interests = withContext(Dispatchers.IO) {
      runCatching { com.immortal.launcher.memory.InterestWidgetsHome.briefingLines(context, owner.id) }
          .getOrElse { Log.w("ImmortalBriefing", "interests unavailable (${it.javaClass.simpleName})"); emptyList() }
    }
  }
  LaunchedEffect(owner.id) {
    reminders = withContext(Dispatchers.IO) {
      runCatching { ReminderVisibility.briefingTitles(ReminderStore.current(context), owner, ui.people) }
          .getOrElse { Log.w("ImmortalBriefing", "personal reminders unavailable", it); emptyList() }
    }
    day = withContext(Dispatchers.IO) { loadWhosThereDay(context.applicationContext, owner, ui.people) }
  }
  val mine = BriefingPersonalInputs(owner.name, BriefingPersonalPolicy.hidePrivate(ui, holdOver), reminders = reminders,
      interests = interests, kidsMode = ui.kids)
  return day?.let(mine::withDay) ?: mine
}

