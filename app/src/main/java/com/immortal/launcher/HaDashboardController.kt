/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the dashboard's network side: the 30 s house poll, service calls with optimistic state and
 * revert-on-failure, sensor history. State is two immutable values ([state], [session]) replaced
 * on the main thread; all decisions live in the pure [HaDashboardState] / [HaDashboardSession].
 *
 * Honours Control Center's operator dry run ([CcDebugStore.dryRun], fleet `cc_debug`): with it on,
 * nothing is sent to Home Assistant and every call reports success.
 */
internal class HaDashboardController(context: Context, private val scope: CoroutineScope) {

  private val app = context.applicationContext

  var state by mutableStateOf(if (HaConfig.isConfigured(app)) HaDashboardState.Loading else HaDashboardState.NotConfigured)
    private set
  var session by mutableStateOf(HaDashboardSession())
    private set

  /** The household's Control Center settings: what asks first and what kids mode hides. */
  var settings by mutableStateOf(ControlCenterConfig.Settings())
    private set

  private val gate = HaDashboardGate(decide = { HaDashboardGuard.decide(it, state.house, rules()) },
      now = SystemClock::uptimeMillis, send = ::send, refuse = ::refuse)

  /** Read at the tap, so a change from the phone counts at once (in memory since the first refresh). */
  private fun rules(): HaDashboardGuard.Rules {
    settings = ControlCenterConfig.load(app)
    return haHouseRules(app, settings)
  }

  /** The question on the screen, null when none. */
  val question: HaDashboardGuard.Question? get() = gate.question

  private var serial = 0L
  private var settleJob: Job? = null

  /** Fetch now and then every [POLL_MS] until the caller's scope stops (screen left). */
  suspend fun poll() {
    if (!HaConfig.isConfigured(app)) { state = HaDashboardState.NotConfigured; return }
    if (state == HaDashboardState.NotConfigured) state = HaDashboardState.Loading
    while (true) {
      refresh()
      delay(POLL_MS)
    }
  }

  suspend fun refresh() {
    settings = withContext(Dispatchers.IO) { ControlCenterConfig.load(app) }
    val result = withContext(Dispatchers.IO) { HaDashboardApi.fetchHouse(app) }
    if (result !is HaResult.Ok) Log.w(TAG, "house fetch: ${result.javaClass.simpleName}")
    state = HaDashboardState.after(state, result, System.currentTimeMillis())
    session = if (result is HaResult.Ok) session.fetched() else session.unread()
    gate.recheck()
    loadHistory()
  }

  /** "Try again" / "Check again" on a full-screen state or the offline banner. */
  fun retry() {
    if (state.house == null) state = HaDashboardState.Loading
    scope.launch { refresh() }
  }

  fun select(roomId: String) {
    session = session.select(roomId)
    loadHistory()
  }

  /** The one way in for every tap: asks first where the household chose so ([HaDashboardGate]). */
  fun run(action: HaDashboardSession.Action) {
    if (!refusedOffline(action)) gate.request(action)
  }

  fun confirm(question: HaDashboardGuard.Question) = gate.confirm(question)

  fun questionShown(question: HaDashboardGuard.Question) = gate.shown(question)

  fun cancelQuestion() = gate.cancel()

  fun dismissQuestion() = gate.dismiss()

  private fun refusedOffline(action: HaDashboardSession.Action): Boolean {
    if (state !is HaDashboardState.Offline) return false
    val id = ++serial
    show(session.refusedOffline(action, id), id)
    return true
  }

  private fun refuse(text: String) {
    val id = ++serial
    show(session.copy(toast = HaDashboardSession.Toast(text, "alert", serial = id)), id)
  }

  /** Only [gate] calls this; [asked]: the household answered a question first. */
  private fun send(action: HaDashboardSession.Action, asked: Boolean) {
    if (refusedOffline(action)) return
    if (asked && action is HaDashboardSession.Action.Scene) rememberSceneYes(app, action)
    val once = HaDashboardGuard.once(action, asked)
    val id = ++serial
    session = session.begin(action)
    scope.launch {
      val reply = withContext(Dispatchers.IO) {
        if (once) performOnce(action) else if (perform(action)) HaReply.DONE else HaReply.REFUSED
      }
      show(when (reply) {
        HaReply.DONE -> session.succeeded(action, id)
        HaReply.REFUSED -> session.failed(action, id, refused = once)
        HaReply.LOST -> session.unanswered(action, id)
      }, id)
      if (reply != HaReply.REFUSED) settleSoon()
    }
  }

  /** Repeat the toast's failed action; one that asks first asks again. */
  fun retryToast() {
    val action = session.toast?.retry ?: return
    session = session.dismissToast(session.toast?.serial ?: return)
    run(action)
  }

  private fun show(next: HaDashboardSession, id: Long) {
    session = next
    if (next.toast?.serial != id) return
    scope.launch { delay(TOAST_MS); session = session.dismissToast(id) }
  }

  /** HA reports a new state a moment after accepting a call: refetch once it has. */
  private fun settleSoon() {
    settleJob?.cancel()
    settleJob = scope.launch { delay(SETTLE_MS); refresh() }
  }

  /** [perform] for what must arrive once at most ([HaDashboardGuard.once]). */
  private fun performOnce(action: HaDashboardSession.Action): HaReply = when {
    CcDebugStore.dryRun(app) -> HaReply.DONE.also { Log.i(TAG, "dry run: ${action.javaClass.simpleName} not sent") }
    action is HaDashboardSession.Action.Tap -> HaEntityLook.tapService(action.detail).let {
      HaClient.callOnce(app, it.domain, it.service, action.detail.entityId)
    }
    action is HaDashboardSession.Action.Scene -> HaClient.callOnce(app, "scene", "turn_on", action.id)
    // The worst answer counts: one lost reply means somebody has to look.
    action is HaDashboardSession.Action.AllOff ->
      action.details.map { HaClient.callOnce(app, it.domain, "turn_off", it.entityId) }.maxByOrNull { it.ordinal } ?: HaReply.DONE
    else -> if (perform(action)) HaReply.DONE else HaReply.REFUSED // dimmer and thermostat never ask
  }

  private fun perform(action: HaDashboardSession.Action): Boolean {
    if (CcDebugStore.dryRun(app)) return true.also { Log.i(TAG, "dry run: ${action.javaClass.simpleName} not sent") }
    return when (action) {
      is HaDashboardSession.Action.Tap -> HaEntityLook.tapService(action.detail).let {
        HaClient.callService(app, it.domain, it.service, action.detail.entityId)
      }
      is HaDashboardSession.Action.Dim -> HaDashboardApi.setBrightness(app, action.detail.entityId, action.pct)
      is HaDashboardSession.Action.Temp -> HaDashboardApi.setTemperature(app, action.detail.entityId, action.target)
      is HaDashboardSession.Action.AllOff ->
        action.details.map { HaClient.callService(app, it.domain, "turn_off", it.entityId) }.all { it }
      is HaDashboardSession.Action.Scene -> HaClient.activate(app, action.id)
    }
  }

  private fun loadHistory() {
    val house = state.house ?: return
    val room = session.room(house) ?: return
    room.details.filter { it.domain == "sensor" && it.entityId !in session.history }.forEach { d ->
      // Mark as requested so a poll doesn't refetch; an empty series just draws no sparkline.
      session = session.withHistory(d.entityId, emptyList())
      scope.launch {
        val values = withContext(Dispatchers.IO) { HaDashboardApi.fetchHistory(app, d.entityId) }
        if (values.isNotEmpty()) session = session.withHistory(d.entityId, values)
      }
    }
  }

  companion object {
    private const val TAG = "HaDashboard"
    private const val POLL_MS = 30_000L
    private const val TOAST_MS = 3_200L
    private const val SETTLE_MS = 1_500L
  }
}

/** What the Home Assistant page and Home's card go by: [settings], and what the household said yes to before. */
internal fun haHouseRules(app: Context, settings: ControlCenterConfig.Settings) =
    HaDashboardGuard.Rules(settings, ControlCenterConfig.scenesSeen(app),
        ControlCenter.state(app).value.registry?.tesla ?: CcTeslaIds.NONE, ControlCenterConfig.blindScenesApproved(app))

/** The household said yes to [action], on the Home Assistant page or on Home's card. */
internal fun rememberSceneYes(app: Context, action: HaDashboardSession.Action.Scene) {
  if (HaDashboardGuard.approves(action)) ControlCenterConfig.approveBlindScene(app, action.id)
  else if (action.members != null) ControlCenterConfig.markSceneSeen(app, action.id)
}
