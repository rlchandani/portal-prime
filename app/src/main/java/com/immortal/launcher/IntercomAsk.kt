/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.immortal.launcher.IntercomAskBook.Status
import com.immortal.launcher.IntercomAskWire.Answer
import com.immortal.launcher.IntercomAskWire.End
import com.immortal.launcher.jarvis.wake.MicClaims
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Intercom "ask to listen" between household Portals (owner-approved 2026-12-04). The asking Portal
 * sends a signed request; the asked room shows who is asking and allows or declines within a minute;
 * on Allow it broadcasts its microphone (with an on-air banner) and the asker listens. One process-
 * wide [LanAudio] carries the session. Main thread only; bus work is posted here.
 */
internal object IntercomAsk {
  private const val TAG = "ImmortalIntercomAsk"
  private const val RESEND_MS = 2_000L
  private const val TICK_MS = 1_000L
  private const val CONNECT_ATTEMPTS = 4
  private const val CONNECT_GAP_MS = 1_200L
  private const val WATCH_MS = 500L

  /** The asked room's pending request, shown by [presenter] until answered or the minute ends. */
  data class Incoming(val sid: String, val from: String, val fromName: String, val deadlineMs: Long)

  /** This room is broadcasting to [to] after an Allow. */
  data class OnAir(val sid: String, val to: String, val toName: String, val sinceMs: Long,
      /** Who is really listening: another Portal of the household can have joined, or stayed when the first one went. */
      val listening: List<String> = listOf(toName))

  /** Shows the asked room's dialog and the on-air banner; installed by the UI layer. */
  interface Presenter {
    fun showRequest(context: Context, incoming: Incoming)
    fun onAirChanged(context: Context, onAir: OnAir?)
  }

  @Volatile var presenter: Presenter? = null
  var clock: () -> Long = System::currentTimeMillis

  private val main = Handler(Looper.getMainLooper())
  private val random = SecureRandom()
  private val lan by lazy { LanAudio() }
  private var installed = false

  private val mutableAsking = MutableStateFlow<Status>(Status.Idle)
  private var listener: Context? = null
  private val loss = IntercomLoss({ delayMs, block -> main.postDelayed(HouseholdBus.contained("listen_loss", block), delayMs) },
      SystemClock::elapsedRealtime) { listener?.let(IntercomLinkAlert::lost) }
  /** Says that listening is over; also for the older ways of listening, which share its rules. */
  val endSound = IntercomEndSound({ delayMs, block -> main.postDelayed(HouseholdBus.contained("listen_end_sound", block), delayMs) },
      IntercomLinkAlert::ended)
  private val ending = IntercomAskEnding(mutableAsking, loss, endSound::ring)
  /** The Intercom pages in front; the last one to go ends what it started. */
  val pages = IntercomPages { delayMs, block -> main.postDelayed(HouseholdBus.contained("intercom_page", block), delayMs) }
  private val mutableIncoming = MutableStateFlow<Incoming?>(null)
  private val mutableOnAir = MutableStateFlow<OnAir?>(null)
  private val mutableLink = MutableStateFlow<LanLink?>(null)
  /** While listening: lost or back again; null until the first loss. */
  val link: StateFlow<LanLink?> = mutableLink.asStateFlow()
  val asking: StateFlow<Status> = mutableAsking.asStateFlow()
  val incoming: StateFlow<Incoming?> = mutableIncoming.asStateFlow()
  val onAir: StateFlow<OnAir?> = mutableOnAir.asStateFlow()

  fun install(context: Context) {
    if (installed) return
    installed = true
    val app = context.applicationContext
    HouseholdBus.register(IntercomAskWire.REQUEST) { _, m ->
      IntercomAskWire.decodeRequest(m.body)?.let { r -> main.post(HouseholdBus.contained(IntercomAskWire.REQUEST) { onRequest(app, m.from, r) }) }
    }
    HouseholdBus.register(IntercomAskWire.ANSWER) { _, m ->
      IntercomAskWire.decodeAnswer(m.body)?.let { a -> main.post(HouseholdBus.contained(IntercomAskWire.ANSWER) { onAnswer(app, m.from, a) }) }
    }
    HouseholdBus.register(IntercomAskWire.END) { _, m ->
      IntercomAskWire.decodeEnd(m.body)?.let { e -> main.post(HouseholdBus.contained(IntercomAskWire.END) { onEnd(app, m.from, e) }) }
    }
  }

  // ---- Asking Portal -------------------------------------------------------------------------

  /** Starts asking [peer]; false when this Portal is already in a request or a session. */
  fun ask(context: Context, peer: IntercomAskBook.Peer): Boolean {
    val app = context.applicationContext
    val self = DinnerCall.selfId(app) ?: return false
    if (IntercomAskBook.sid(mutableAsking.value) != null || mutableOnAir.value != null) return false
    val sid = newSid()
    mutableAsking.value = IntercomAskBook.start(peer, sid, clock())
    sendRequest(app, IntercomAskWire.Request(sid, self, DinnerCall.selfName(app), peer.id))
    scheduleAskTick(app, sid)
    return true
  }

  /** The asker's Cancel, or Stop while listening: ends it on both Portals. */
  fun cancel(context: Context) = end(context.applicationContext) { ending.byHand() }

  /** The page is gone, whatever took it away. Ends it on both Portals, and the row keeps the reason. */
  fun leave(context: Context) {
    val app = context.applicationContext
    end(app) { ending.byLeaving(app, person = PersonHere.left()) }
  }

  private fun end(app: Context, close: () -> Unit) {
    val status = mutableAsking.value
    val sid = IntercomAskBook.sid(status) ?: return
    val peer = IntercomAskBook.peer(status) ?: return
    val why = if (status is Status.Asking) End.Why.CANCELLED else End.Why.STOPPED
    if (status !is Status.Asking) lan.stop()
    send(app, IntercomAskWire.END, IntercomAskWire.encode(End(sid, peer.id, why)))
    close()
  }

  /** Clears a finished outcome (declined, no answer, ended) back to the plain row. */
  fun dismissOutcome() {
    if (IntercomAskBook.sid(mutableAsking.value) == null) mutableAsking.value = Status.Idle
  }

  private fun scheduleAskTick(app: Context, sid: String) {
    var sinceResend = 0L
    val tick = object : Runnable {
      override fun run() {
        val status = mutableAsking.value
        if (status !is Status.Asking || status.sid != sid) return
        val next = IntercomAskBook.tick(status, clock())
        if (next != status) {
          mutableAsking.value = next
          send(app, IntercomAskWire.END, IntercomAskWire.encode(End(sid, status.peer.id, End.Why.TIMEOUT)))
          return
        }
        sinceResend += TICK_MS
        // The bus has no delivery receipt: repeat the request until the room says it is showing it.
        if (!status.seen && sinceResend >= RESEND_MS) {
          sinceResend = 0
          DinnerCall.selfId(app)?.let { sendRequest(app, IntercomAskWire.Request(sid, it, DinnerCall.selfName(app), status.peer.id)) }
        }
        main.postDelayed(this, TICK_MS)
      }
    }
    main.postDelayed(tick, TICK_MS)
  }

  private fun onAnswer(app: Context, signedFrom: String, answer: Answer) {
    val status = mutableAsking.value
    if (DinnerCall.selfId(app) != answer.to) return
    // Allowed while we were leaving: that room has just opened its microphone for nobody.
    if (IntercomAskBook.allowedTooLate(status, answer.sid, answer.kind)) {
      send(app, IntercomAskWire.END, IntercomAskWire.encode(End(answer.sid, signedFrom, End.Why.STOPPED)))
      return
    }
    if (IntercomAskBook.peer(status)?.id != signedFrom) return
    val next = IntercomAskBook.onAnswer(status, answer.sid, answer.kind, clock())
    mutableAsking.value = next
    if (next is Status.Connecting) connect(app, next, attempt = 1)
  }

  /** The room binds its broadcast as it answers, so the first connect can race it: retry briefly. */
  private fun connect(app: Context, connecting: Status.Connecting, attempt: Int) {
    val credentials = IntercomCredentials.load(app)
    if (credentials == null) {
      mutableAsking.value = Status.Ended(connecting.peer, IntercomCredentials.SETUP_MESSAGE)
      return
    }
    mutableLink.value = null
    listener = app
    loss.over()
    endSound.cancel()
    lan.startListening(connecting.peer.host, credentials, onLink = { link ->
      main.post(HouseholdBus.contained("listen_link") {
        if ((mutableAsking.value as? Status.Listening)?.sid != connecting.sid) return@contained
        mutableLink.value = link
        loss.told(link)
      })
    }) { connected ->
      main.post(HouseholdBus.contained("listen_connect") {
        if (mutableAsking.value != connecting) return@contained
        when {
          connected && lan.isActive -> {
            mutableAsking.value = Status.Listening(connecting.peer, connecting.sid, clock())
            watchListening(app, connecting.sid)
          }
          attempt < CONNECT_ATTEMPTS -> main.postDelayed({ connect(app, connecting, attempt + 1) }, CONNECT_GAP_MS)
          else -> {
            mutableAsking.value = Status.Ended(connecting.peer, "Couldn't connect to ${connecting.peer.name}")
            send(app, IntercomAskWire.END, IntercomAskWire.encode(End(connecting.sid, connecting.peer.id, End.Why.STOPPED)))
          }
        }
      })
    }
  }

  private fun watchListening(app: Context, sid: String) {
    main.postDelayed(object : Runnable {
      override fun run() {
        val status = mutableAsking.value
        if (status !is Status.Listening || status.sid != sid) return
        if (!lan.isActive) {
          ending.byItself(app, lan.ended?.text ?: "Connection to ${status.peer.name} ended")
          send(app, IntercomAskWire.END, IntercomAskWire.encode(End(sid, status.peer.id, End.Why.STOPPED)))
          return
        }
        main.postDelayed(this, WATCH_MS)
      }
    }, WATCH_MS)
  }

  // ---- Asked Portal --------------------------------------------------------------------------

  private fun onRequest(app: Context, signedFrom: String, req: IntercomAskWire.Request) {
    val showing = mutableIncoming.value
    val onAir = mutableOnAir.value
    val decision = IntercomAskInbox.decide(req, signedFrom, DinnerCall.selfId(app), showing?.sid, onAir?.sid,
        micBusy = busy(app), micAllowed = micAllowed(app))
    when (decision) {
      IntercomAskInbox.Decision.IGNORE -> Unit
      IntercomAskInbox.Decision.DUPLICATE -> if (showing?.sid == req.sid) answer(app, req.sid, req.from, Answer.Kind.SEEN)
      IntercomAskInbox.Decision.BUSY -> answer(app, req.sid, req.from, Answer.Kind.BUSY)
      IntercomAskInbox.Decision.NO_MIC -> answer(app, req.sid, req.from, Answer.Kind.NO_MIC)
      IntercomAskInbox.Decision.SHOW -> {
        val incoming = Incoming(req.sid, req.from, req.fromName, clock() + IntercomAskBook.ANSWER_WINDOW_MS)
        mutableIncoming.value = incoming
        answer(app, req.sid, req.from, Answer.Kind.SEEN)
        main.postDelayed({ if (mutableIncoming.value?.sid == req.sid) mutableIncoming.value = null },
            IntercomAskBook.ANSWER_WINDOW_MS)
        val shown = presenter
        if (shown == null) Log.w(TAG, "no presenter installed; request from ${req.fromName} not shown")
        else shown.showRequest(app, incoming)
      }
    }
  }

  /** Allow on the asked room: start the broadcast, then tell the asker. False when it can't be started. */
  fun allow(context: Context): Boolean {
    val app = context.applicationContext
    val incoming = mutableIncoming.value ?: return false
    mutableIncoming.value = null
    val credentials = IntercomCredentials.load(app)
    return IntercomAskInbox.allow(busy(app), ready = credentials != null && micAllowed(app),
        refuse = { kind -> answer(app, incoming.sid, incoming.from, kind) }) { credentials?.let { broadcast(app, incoming, it) } }
  }

  private fun broadcast(app: Context, incoming: Incoming, credentials: IntercomCredentials) {
    lan.startBroadcast(credentials, asked = true) { started ->
      main.post(HouseholdBus.contained("listen_broadcast") {
        if (started && lan.isActive) {
          val onAir = OnAir(incoming.sid, incoming.from, incoming.fromName, clock())
          mutableOnAir.value = onAir
          presenter?.onAirChanged(app, onAir)
          answer(app, incoming.sid, incoming.from, Answer.Kind.ALLOW)
          watchOnAir(app, incoming.sid)
        } else {
          Log.w(TAG, "broadcast for ${incoming.fromName} did not start")
          answer(app, incoming.sid, incoming.from, Answer.Kind.NO_MIC)
        }
      })
    }
  }

  fun decline(context: Context) {
    val incoming = mutableIncoming.value ?: return
    mutableIncoming.value = null
    answer(context.applicationContext, incoming.sid, incoming.from, Answer.Kind.DECLINE)
  }

  /** Stop on the asked room's banner: ends the broadcast and tells the asker. */
  fun stopOnAir(context: Context) {
    val onAir = mutableOnAir.value ?: return
    endOnAir(context.applicationContext)
    send(context.applicationContext, IntercomAskWire.END, IntercomAskWire.encode(End(onAir.sid, onAir.to, End.Why.STOPPED)))
  }

  private fun endOnAir(app: Context) {
    lan.stop()
    mutableOnAir.value = null
    presenter?.onAirChanged(app, null)
  }

  private fun watchOnAir(app: Context, sid: String) {
    val since = SystemClock.elapsedRealtime()
    main.postDelayed(object : Runnable {
      override fun run() {
        val onAir = mutableOnAir.value
        if (onAir == null || onAir.sid != sid) return
        val overTime = IntercomAskBook.overTime(since, SystemClock.elapsedRealtime(), IntercomAskBook.ON_AIR_LIMIT_MS)
        if (overTime || !lan.isActive) { stopOnAir(app); return }
        val listening = IntercomAskBook.listening(lan.listeners, onAir.to, onAir.toName) { id ->
          CallingStore.peers.value.firstOrNull { it.id == id }?.name
        }
        if (listening != onAir.listening) {
          val now = onAir.copy(listening = listening)
          mutableOnAir.value = now
          presenter?.onAirChanged(app, now)
        }
        main.postDelayed(this, WATCH_MS)
      }
    }, WATCH_MS)
  }

  private fun onEnd(app: Context, signedFrom: String, end: End) {
    val incoming = mutableIncoming.value
    if (incoming != null && incoming.sid == end.sid && incoming.from == signedFrom) mutableIncoming.value = null
    val onAir = mutableOnAir.value
    // The one that was allowed stopped. The room closes, also for another Portal that had joined: nobody allowed that one.
    // It is told that the broadcast ended, and hears it.
    if (onAir != null && onAir.sid == end.sid && onAir.to == signedFrom) endOnAir(app)
    val asking = mutableAsking.value
    val peer = IntercomAskBook.peer(asking)
    if (IntercomAskBook.sid(asking) == end.sid && peer?.id == signedFrom && end.why == End.Why.STOPPED) {
      lan.stop()
      ending.byItself(app, "${peer.name} stopped sharing")
    }
  }

  // ---- Plumbing ------------------------------------------------------------------------------

  private fun answer(app: Context, sid: String, to: String, kind: Answer.Kind) {
    send(app, IntercomAskWire.ANSWER, IntercomAskWire.encode(Answer(sid, to, kind, DinnerCall.selfName(app))))
  }

  private fun sendRequest(app: Context, request: IntercomAskWire.Request) =
      send(app, IntercomAskWire.REQUEST, IntercomAskWire.encode(request))

  private fun send(app: Context, type: String, body: org.json.JSONObject) {
    if (!HouseholdBus.send(app, type, body)) Log.w(TAG, "$type not sent: household key or device id missing")
  }

  private fun busy(app: Context): Boolean =
      IntercomAskInbox.busy(MicClaims.active, ourCall = CallNow.call != null, otherCall = RoutineScheduler.inCall(app))

  private fun micAllowed(app: Context): Boolean =
      app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  private fun newSid(): String = ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }
}
