/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.security.SecureRandom
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Move to <room>": hands the playing YouTube queue to another Portal in the household.
 *
 * Transport (see [MusicHandoffWire], [MusicHandoffAuth], [MusicHandoffNet]): the source broadcasts
 * a tiny signed `music_offer` naming the target and its own LAN address; the target decides
 * (quiet hours, routine on screen, call), then pulls the queue from the source's signed
 * `/remote/musicpeer` route, adopts it, brings the music screen up (playback must be on screen),
 * and acks the outcome. Pull keeps the queue (up to 200 songs, far over one datagram) off UDP and
 * needs no address book: the dinner roster knows rooms, not IPs. The source pauses only after the
 * target acks "playing"; every other outcome leaves it playing with a reason.
 *
 * Bus handlers run on the bus thread, HTTP on its own; state is a thread-safe [MutableStateFlow].
 */
internal object MusicHandoff {
  private const val TAG = "HearthpaneMusicMove"
  private val main by lazy { Handler(Looper.getMainLooper()) }
  private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }
  internal val io = Executors.newSingleThreadExecutor { r -> Thread(r, "hearthpane-music-move").apply { isDaemon = true } }
  private val random = SecureRandom()
  private val moveFlow = MutableStateFlow<MusicMoveState>(MusicMoveState.Idle)
  private val noticeFlow = MutableStateFlow<Notice?>(null)
  @Volatile private var installed = false
  private var receiving: Job? = null
  /** The offer [receiving] is waiting on (id to sender), so a newer offer can still answer it. */
  private var receivingOffer: Pair<String, String>? = null

  /** A one-off message for the music screen's toast; [seq] grows so each shows once. */
  data class Notice(val text: String, val seq: Int)

  val move: StateFlow<MusicMoveState> = moveFlow.asStateFlow()
  val notice: StateFlow<Notice?> = noticeFlow.asStateFlow()

  fun install(context: Context) {
    if (installed) return
    installed = true
    HouseholdBus.register(MusicHandoffWire.OFFER) { c, m -> MusicHandoffWire.decodeOffer(m.body)?.let { onOffer(c, m.from, it) } }
    HouseholdBus.register(MusicHandoffWire.ACK) { c, m -> MusicHandoffWire.decodeAck(m.body)?.let { onAck(c, m.from, it) } }
    HouseholdBus.register(MusicHandoffWire.RECALL) { c, m -> MusicHandoffWire.decodeRecall(m.body)?.let { onRecall(c, m.from, it) } }
    // Music playing here again (a tap on Play, or a "Bring it back" arriving) ends "Playing in …".
    scope.launch {
      YouTubeMusicEngine.state.map { it.isPlaying }.distinctUntilChanged().collect { playing ->
        if (playing) moveFlow.update(MusicMoveMachine::playingHere)
      }
    }
  }

  /** The household is set up (key + identity), so "Move to…" can be offered. */
  fun available(context: Context): Boolean = HouseholdKey.get(context) != null && DinnerCall.selfId(context) != null

  fun rooms(context: Context, nowMs: Long): List<MusicMoveRoom> =
      MusicMoveRooms.from(DinnerCall.peers.value, DinnerCall.selfId(context), nowMs)

  /** Ask the other Portals to say hello now, so the room list shows who is on. */
  fun refreshRooms(context: Context) = DinnerCall.hello(context, force = true)

  fun moveTo(context: Context, room: MusicMoveRoom) {
    val app = context.applicationContext
    val id = newId()
    val step = transition { MusicMoveMachine.start(it, id, room.id, room.name, now()) }
    if ((step.state as? MusicMoveState.Offering)?.id != id) return
    sendOffer(app, id, room.id, room.name)
  }

  /** "Bring it back": asks the Portal playing our music to move it here. */
  fun bringBack(context: Context) {
    val app = context.applicationContext
    val id = newId()
    val step = transition { MusicMoveMachine.recall(it, id, now()) }
    val recalling = step.state as? MusicMoveState.Recalling ?: return
    if (recalling.id != id) return
    sendRecall(app, recalling)
  }

  /**
   * Follow-me: pull the music playing in [sourceId] here through the same recall as "Bring it back"
   * (the source answers with an offer this Portal accepts as a recall). Returns the recall id once
   * it's sent, else null (another move is out, or the household is unreachable).
   */
  fun follow(context: Context, sourceId: String, sourceName: String): String? {
    val app = context.applicationContext
    val id = newId()
    val step = transition { MusicMoveMachine.follow(it, id, sourceId, sourceName, now()) }
    val recalling = step.state as? MusicMoveState.Recalling
    if (recalling?.id != id) {
      Log.i(TAG, "follow from $sourceName: not started (state=${step.state.javaClass.simpleName})")
      return null
    }
    return id.takeIf { sendRecall(app, recalling) }
  }

  private fun sendRecall(app: Context, recalling: MusicMoveState.Recalling): Boolean {
    val sent = HouseholdBus.send(app, MusicHandoffWire.RECALL,
        MusicHandoffWire.encode(MusicHandoffWire.Recall(recalling.id, recalling.targetId, DinnerCall.selfName(app))))
    Log.i(TAG, "${if (recalling.follow) "follow" else "bring back"}: recall to ${recalling.targetName} sent=$sent")
    if (!sent) transition { s ->
      if ((s as? MusicMoveState.Recalling)?.id != recalling.id) MusicMoveStep(s)
      else MusicMoveStep(if (recalling.follow) MusicMoveState.Idle else MusicMoveState.Handed(recalling.targetId, recalling.targetName),
          toast = "Couldn't reach ${recalling.targetName}.")
    }
    else main.postDelayed({ tick() }, MusicMoveMachine.ANSWER_MS)
    return sent
  }

  /** Called by [MusicHandoffNet] when the target fetches: serves offer [offerId] once, to [caller] only. */
  internal fun claim(offerId: String, caller: String): Boolean {
    var allowed = false
    moveFlow.update { s -> MusicMoveMachine.claim(s, offerId, caller, now()).also { allowed = it.allowed }.state }
    return allowed
  }

  // ---- source side ----

  private fun sendOffer(app: Context, id: String, targetId: String, targetName: String) {
    io.execute {
      val host = HouseholdListSync.lanAddress()
      val offer = host?.let { MusicHandoffWire.Offer(id, targetId, it, FleetConfig.port(app), DinnerCall.selfName(app)) }
      val sent = offer != null && HouseholdBus.send(app, MusicHandoffWire.OFFER, MusicHandoffWire.encode(offer))
      Log.i(TAG, "offer to $targetName: lanAddress=${host != null} sent=$sent")
      if (!sent) {
        transition { s ->
          if ((s as? MusicMoveState.Offering)?.id != id) MusicMoveStep(s)
          else MusicMoveStep(MusicMoveState.Idle, toast = "Couldn't reach $targetName. The music is still playing here.")
        }
        return@execute
      }
      main.postDelayed({ tick() }, MusicMoveMachine.FETCH_MS)
      main.postDelayed({ tick() }, MusicMoveMachine.ANSWER_MS)
    }
  }

  private fun onAck(context: Context, from: String, ack: MusicHandoffWire.Ack) {
    if (ack.to != DinnerCall.selfId(context)) return
    transition { MusicMoveMachine.ack(it, from, ack) }
  }

  private fun tick() {
    transition { MusicMoveMachine.tick(it, now()) }
  }

  // ---- target side ----

  private fun onOffer(context: Context, from: String, offer: MusicHandoffWire.Offer) {
    if (offer.to != DinnerCall.selfId(context)) return
    val recall = MusicMoveMachine.isRecallOffer(moveFlow.value, from, offer.id)
    Log.i(TAG, "offer from ${offer.fromName}: recall=$recall state=${moveFlow.value.javaClass.simpleName}")
    val quiet = DinnerQuiet.isQuiet(ChimeConfig.load(context), System.currentTimeMillis(), TimeZone.getDefault())
    val decline = MusicTargetPolicy.decide(quiet, RoutineScreenState.ownsScreen(), RoutineScheduler.busy(context), recall)
    if (decline != null) {
      Log.i(TAG, "declined a move from ${offer.fromName}: $decline")
      return ack(context, offer.id, from, decline)
    }
    // Mid-move ourselves: adopting now would send our target this sender's music (found 2026-12-05).
    if (!recall && moveFlow.value is MusicMoveState.Offering) {
      Log.i(TAG, "declined a move from ${offer.fromName}: this Portal is moving its own music")
      return ack(context, offer.id, from, MusicHandoffStatus.FAILED)
    }
    io.execute {
      val queue = runCatching { MusicHandoffNet.fetch(context, offer) }
          .onFailure { Log.i(TAG, "queue fetch failed: ${it.javaClass.simpleName}") }.getOrNull()
      if (queue == null) ack(context, offer.id, from, MusicHandoffStatus.FAILED)
      else main.post(HouseholdBus.contained(MusicHandoffWire.OFFER) { present(context, offer, from, queue) })
    }
  }

  /** Main thread: adopt the queue, bring the music screen up, and report once the player plays. */
  private fun present(context: Context, offer: MusicHandoffWire.Offer, from: String, queue: MusicHandoffQueue) {
    // A newer offer replaces the one still starting: answer that sender instead of leaving it waiting 45 s.
    receivingOffer?.takeIf { receiving?.isActive == true }?.let { (id, sender) -> ack(context, id, sender, MusicHandoffStatus.FAILED) }
    receiving?.cancel()
    val recall = MusicMoveMachine.isRecallOffer(moveFlow.value, from, offer.id)
    val before = YouTubeMusicEngine.state.value
    val previous = before.queue.current?.track?.videoId
    YouTubeMusicEngine.adopt(queue.toQueue(), queue.positionMs)
    // Re-opening an already visible music screen hides and re-shows it, which pauses the player the
    // adopt just started ("Bring it back" stuck). Only open it when it isn't showing; otherwise wake.
    if (before.foreground) ScreenControl.wake(context) else openMusicScreen(context)
    val started = SystemClock.elapsedRealtime()
    receivingOffer = offer.id to from
    receiving = scope.launch {
      val status = withTimeoutOrNull(MusicTargetPolicy.START_MS) {
        YouTubeMusicEngine.state.mapNotNull {
          MusicTargetPolicy.progress(it, SystemClock.elapsedRealtime() - started, previous)
        }.first()
      } ?: MusicHandoffStatus.FAILED
      ack(context, offer.id, from, status)
      receivingOffer = null
      if (status == MusicHandoffStatus.PLAYING) notify("Playing here from ${offer.fromName}")
      else if (recall) transition { MusicMoveMachine.recallArrived(it, offer.id) }
      if (status == MusicHandoffStatus.NEEDS_TAP) notify("Tap Play to start the music")
    }
  }

  private fun onRecall(context: Context, from: String, recall: MusicHandoffWire.Recall) {
    if (recall.to != DinnerCall.selfId(context)) return
    val hasCurrent = YouTubeMusicEngine.state.value.queue.current != null
    Log.i(TAG, "recall from ${recall.fromName}: current=$hasCurrent state=${moveFlow.value.javaClass.simpleName}")
    if (!hasCurrent) return ack(context, recall.id, from, MusicHandoffStatus.NOTHING)
    val step = transition { MusicMoveMachine.start(it, recall.id, from, recall.fromName, now()) }
    if ((step.state as? MusicMoveState.Offering)?.id != recall.id) return ack(context, recall.id, from, MusicHandoffStatus.FAILED)
    sendOffer(context.applicationContext, recall.id, from, recall.fromName)
  }

  private fun ack(context: Context, id: String, to: String, status: MusicHandoffStatus) {
    HouseholdBus.send(context, MusicHandoffWire.ACK,
        MusicHandoffWire.encode(MusicHandoffWire.Ack(id, to, status, DinnerCall.selfName(context))))
  }

  /** Playback must be on screen and visible: wake, leave the screensaver and open Hearthpane's music. */
  internal fun openMusicScreen(context: Context) {
    if (ScreenOwner.interrupting() != null) { Log.i(TAG, "an alarm has the screen; music screen not opened"); return }
    ScreenControl.wake(context)
    runCatching {
      context.startActivity(Intent(context, HomeActivity::class.java).putExtra(APPROVED_HOME_MUSIC, true)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { Log.w(TAG, "couldn't open the music screen", it) }
  }

  // ---- helpers ----

  /** Applies [f] atomically, then its effects (pause here, toast). */
  private fun transition(f: (MusicMoveState) -> MusicMoveStep): MusicMoveStep {
    var step = MusicMoveStep(MusicMoveState.Idle)
    moveFlow.update { s -> f(s).also { step = it }.state }
    if (step.pauseLocal) YouTubeMusicEngine.pause()
    step.toast?.let(::notify)
    return step
  }

  /** Shows [text] as the music screen's right-pane toast (also used by music shared from a phone). */
  internal fun announce(text: String) = notify(text)

  private fun notify(text: String) = noticeFlow.update { Notice(text, (it?.seq ?: 0) + 1) }

  private fun now(): Long = System.currentTimeMillis()

  private fun newId(): String = ByteArray(6).also(random::nextBytes).let(HouseholdKey::toHex)
}
