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
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Keeps this Portal's reminders in step with the other Portals, exactly like chores: a change here
 * broadcasts a signed `reminders_rev` signal (keyed digest + LAN address); a Portal whose replica
 * differs POSTs its sealed replica to the sender's `/remote/reminderspeer` and merges the sealed,
 * signed reply, so both sides end up with the union. A Portal that starts announces itself, which
 * is the catch-up path after being off; [beat] repairs what got lost. Failed exchanges are tried again ([PeerRetries]).
 */
internal object ReminderSync {
  private const val TAG = "HearthpaneRemindersSync"
  private const val MAX_RESPONSE = 2 * 1024 * 1024
  private const val CONNECT_MS = 3_000
  private const val READ_MS = 5_000

  private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "hearthpane-reminders-net").apply { isDaemon = true } }
  private val main by lazy { Handler(Looper.getMainLooper()) }
  private val random = SecureRandom()
  @Volatile private var appContext: Context? = null
  private val retries: PeerRetries = PeerRetries(later = { delayMs, retry -> main.postDelayed(retry, delayMs) },
      cancel = { main.removeCallbacks(it) }, attempt = { signal -> appContext?.let { exchangeLater(it, signal) } })

  /** Every quarter of an hour ([HouseholdBeat]): says what this Portal has and tries again what failed. */
  fun beat(context: Context) {
    signal(context)
    retries.beat()
  }

  fun signal(context: Context) {
    val app = context.applicationContext
    net.execute {
      val key = HouseholdKey.get(app) ?: return@execute
      val host = HouseholdListSync.lanAddress() ?: return@execute
      val digest = ReminderCodec.digest(ReminderStore.current(app), key)
      HouseholdBus.send(app, ReminderPeerAuth.SIGNAL_TYPE,
          HouseholdListPeerAuth.signalBody(HouseholdListPeerAuth.Signal(digest, host, FleetConfig.port(app))))
    }
  }

  /** Bus handler for [ReminderPeerAuth.SIGNAL_TYPE] (listener thread; the bus already verified it). */
  fun onSignal(context: Context, message: HouseholdMessage) {
    val signal = HouseholdListPeerAuth.parseSignal(message.body) ?: return
    val key = HouseholdKey.get(context) ?: return
    retries.clear(signal)
    if (signal.digest == ReminderCodec.digest(ReminderStore.current(context), key)) return
    exchangeLater(context.applicationContext, signal)
  }

  private fun exchangeLater(context: Context, signal: HouseholdListPeerAuth.Signal) {
    appContext = context.applicationContext
    net.execute {
      val ok = runCatching { same(context, signal) || exchange(context, signal) }
          .onFailure { Log.i(TAG, "reminders exchange failed: ${it.javaClass.simpleName}") }
          .getOrDefault(false)
      if (ok) retries.clear(signal) else retries.failed(signal)
    }
  }

  /** Another Portal may have brought us what this one has since it spoke. */
  private fun same(context: Context, signal: HouseholdListPeerAuth.Signal): Boolean =
      HouseholdKey.get(context)?.let { key -> signal.digest == ReminderCodec.digest(ReminderStore.current(context), key) } == true

  private fun exchange(context: Context, signal: HouseholdListPeerAuth.Signal): Boolean {
    val key = HouseholdKey.get(context) ?: return false
    val self = RemoteCompanionStore.id(context)
    val nonce = ByteArray(12).also(random::nextBytes).let(HouseholdKey::toHex)
    val body = ReminderPeerAuth.sealedBody(key, nonce, ReminderSeal.REQUEST, HouseholdListSync.selfName(context),
        ReminderStore.current(context))
    val header = ReminderPeerAuth.requestHeader(key, self, nonce, System.currentTimeMillis(), body) ?: return false
    val conn = URL("http", signal.host, signal.port, RemindersPeerRoute.PATH).openConnection() as HttpURLConnection
    try {
      conn.connectTimeout = CONNECT_MS
      conn.readTimeout = READ_MS
      conn.requestMethod = "POST"
      conn.doOutput = true
      conn.instanceFollowRedirects = false
      conn.setRequestProperty("Content-Type", "application/json")
      conn.setRequestProperty(ReminderPeerAuth.HEADER, header)
      val bytes = body.toByteArray(Charsets.UTF_8)
      conn.setFixedLengthStreamingMode(bytes.size)
      conn.outputStream.use { it.write(bytes) }
      if (conn.responseCode != 200) return false
      val text = BoundedRead.reply(conn, MAX_RESPONSE) ?: return false
      val envelope = JSONObject(text)
      val payload = envelope.optString("payload")
      if (!ReminderPeerAuth.verifyResponse(key, nonce, payload, envelope.optString("sig"))) return false
      val theirs = ReminderPeerAuth.openBody(key, nonce, ReminderSeal.RESPONSE, payload) ?: return false
      ReminderStore.update(context, ReminderStore.Source.PEER) { s -> ReminderMerge.merge(s, theirs) to Unit }
      return true
    } finally {
      conn.disconnect()
    }
  }
}
