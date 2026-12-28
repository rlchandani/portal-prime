/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.concurrent.withLock
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink

/**
 * How a post ended. [code] is all that is logged. [mayHaveArrived] is false only when nothing can have left the
 * Portal; [again] when a second try makes sense.
 */
internal enum class RoomLookSent(val code: String, val mayHaveArrived: Boolean, val again: Boolean) {
  /** Home Assistant said yes. It says so for a webhook id it doesn't know too, so this doesn't prove a camera got it. */
  SENT("sent", true, false),
  /** An error status or a redirect, which is never followed. */
  REFUSED("refused", true, false),
  TIMEOUT("timeout", true, true),
  NETWORK("network", true, true),
  UNREACHABLE("unreachable", false, true),
  /** Home Assistant's certificate isn't one this Portal trusts for that name. */
  CERTIFICATE("certificate", false, true),
  BAD_ADDRESS("bad_address", false, false),
  NO_PICTURE("no_picture", false, false),
  /** The permission ended before this post. */
  NOT_ALLOWED("not_allowed", false, false),
  /** The permission ended during the post. */
  CANCELLED("cancelled", true, false),
  /** The card it would need couldn't be noted, so the picture wasn't sent. */
  NOT_STORED("not_stored", false, false),
}

/**
 * How sending a picture ended, over all its tries. [result] is the last one's; [mayHaveArrived] is false only when none
 * of them can have reached Home Assistant.
 */
internal data class RoomLookDelivery(val result: RoomLookSent, val mayHaveArrived: Boolean = result.mayHaveArrived)

/**
 * Posts one picture to Home Assistant's push camera: HTTPS only, the system's certificate check, no redirects, no
 * proxy, one retry; then wipes it. Two minutes later it posts a "No current picture" card, because Home Assistant
 * shows the last picture until another one arrives. Neither the address, the webhook id nor an exception's text (it
 * can quote both) is ever logged.
 *
 * [send] blocks: call it from a worker thread. [later] runs a task after a delay, also on a worker thread. Which Home
 * Assistants are owed a card is kept in [store], so a restart or a new pairing doesn't lose one.
 */
internal class RoomLookSender(
    private val store: RoomLookRepository,
    private val later: (delayMs: Long, task: () -> Unit) -> Unit,
    private val card: () -> ByteArray? = RoomLookCard::render,
    client: OkHttpClient = OkHttpClient(),
    private val timeoutMs: Long = TIMEOUT_MS,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val log: (String) -> Unit = { Log.i(TAG, it) },
) {
  private val http = locked(client, timeoutMs)
  /** One post at a time, so a card can't overtake the next picture. Also guards [due]. */
  private val io = ReentrantLock()
  /** The scheduled card of each target, by identity. A newer picture there replaces it. */
  private var due: Map<RoomLookTarget, Due> = emptyMap()
  /** The latest [sendOwedCards] that still waits for [store]; an older one stops. */
  @Volatile private var reading: Any? = null
  /** The post on its way, for [cancelPicture] and [lastCards]. */
  @Volatile private var flight: Flight? = null
  /** [lastCards] waits for [io]: a card on its way stops and comes back on its schedule. */
  @Volatile private var hurry = false

  /** [overdue]: its time has come already, so it may be tried at any moment. */
  private class Due(val overdue: Boolean)

  private class Flight(val call: Call, val picture: Boolean) {
    @Volatile var cancelled = false
  }

  /**
   * Sends the [picture] of [ticket] and wipes it, however this ends. [leftMs] is [RoomLookGate.leftMs] for that same
   * ticket, with the Portal's facts read anew each time. It is asked right before every post of the picture, the retry
   * included, and a post gets no more time than it says. It is also asked every [CHECK_EVERY_MS] during a post, on
   * another thread: 0, or a failure to answer, stops the post, so a call that starts does too.
   */
  fun send(ticket: RoomLookTicket, picture: RoomLookPicture, leftMs: () -> Long): RoomLookDelivery = try {
    io.withLock { sendNow(ticket.target, picture, leftMs) }.also { log("room picture: ${it.result.code}") }
  } finally {
    picture.wipe()
  }

  /** The permission ended ([RoomLookGate]'s onEnded): stops a picture on its way. Never waits; cards go on. */
  fun cancelPicture() = cancel(flight?.takeIf { it.picture })

  private fun cancel(post: Flight?) {
    if (post == null) return
    post.cancelled = true
    post.call.cancel()
  }

  /**
   * Every overdue card goes now, or once [store] can be read. Call it after a restart and whenever the network is back.
   * A card that waits for its two minutes after a picture isn't hurried.
   */
  fun sendOwedCards() = sendOwedCards(Any().also { reading = it }, 1)

  private fun sendOwedCards(mine: Any, attempt: Int) {
    if (reading !== mine) return
    if (!store.readable) return later(againMs(attempt)) { sendOwedCards(mine, attempt + 1) }
    io.withLock {
      store.state.owedCards.filter { due[it]?.overdue != false }.forEach { scheduleCard(it, 0L, overdue = true) }
    }
  }

  /**
   * The last try for every owed card before "Forget Home Assistant" erases where they go: [current] first, one try
   * each, and each at most an equal part of the time that is left, so one that doesn't answer can't use up the
   * others'. Takes [waitMs] at most. A card that didn't arrive stays owed and scheduled; the gate decides what then.
   */
  fun lastCards(current: RoomLookTarget?, waitMs: Long = LAST_CARDS_WAIT_MS) {
    val end = nowMs() + waitMs
    if (!lockInAHurry(waitMs)) {
      log("room picture last card: ${RoomLookSent.TIMEOUT.code}")
      return
    }
    try {
      val targets = store.state.owedCards.sortedByDescending { it == current } // stable: the others keep their order
      targets.forEachIndexed { i, target ->
        val share = (end - nowMs()) / (targets.size - i)
        if (postLastCard(target, share) != RoomLookSent.SENT && target !in due) scheduleCard(target, CARD_AGAIN_MS, overdue = true)
      }
    } finally {
      io.unlock()
    }
  }

  /** Takes [io], stopping whatever post holds it. */
  private fun lockInAHurry(waitMs: Long): Boolean {
    hurry = true
    try {
      cancel(flight)
      return io.tryLock(waitMs, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      return false
    } finally {
      hurry = false
    }
  }

  private fun sendNow(target: RoomLookTarget, picture: RoomLookPicture, leftMs: () -> Long): RoomLookDelivery {
    val url = target.url() ?: return RoomLookDelivery(RoomLookSent.BAD_ADDRESS)
    val jpeg = picture.bytes() ?: return RoomLookDelivery(RoomLookSent.NO_PICTURE)
    val owedBefore = target in store.state.owedCards
    // Before the post: a crash in between must not leave the picture up.
    if (!store.oweCard(target)) return RoomLookDelivery(RoomLookSent.NOT_STORED)
    var mayHaveArrived = true // also when something unexpected is thrown
    try {
      val delivery = deliver { post(Flight(call(url, jpeg), picture = true), timeoutMs, leftMs) }
      mayHaveArrived = delivery.mayHaveArrived
      return delivery
    } finally {
      if (mayHaveArrived) scheduleCard(target, CARD_AFTER_MS, overdue = false)
      else if (!owedBefore) store.cardSettled(target) // an earlier picture there still needs its card
    }
  }

  private fun scheduleCard(target: RoomLookTarget, delayMs: Long, overdue: Boolean) {
    val token = Due(overdue)
    due = due + (target to token)
    later(delayMs) { sendCard(target, token, 1) }
  }

  /** Tries again until it arrives, less and less often: until then the room stays on someone's dashboard. */
  private fun sendCard(target: RoomLookTarget, token: Due, attempt: Int) {
    val next = io.withLock {
      if (due[target] !== token) return
      if (target !in store.state.owedCards) { // forgotten meanwhile
        due = due - target
        return
      }
      if (postCard(target) == RoomLookSent.SENT) return
      Due(overdue = true).also { due = due + (target to it) }
    }
    later(againMs(attempt)) { sendCard(target, next, attempt + 1) }
  }

  /** Needs no permission: it takes the room off the screen. Under [io], as is [postLastCard]. */
  private fun postCard(target: RoomLookTarget): RoomLookSent =
      settle(target, "card", cardPost(target)?.let { make -> deliver { post(make(), timeoutMs) }.result })

  private fun postLastCard(target: RoomLookTarget, limitMs: Long): RoomLookSent =
      settle(target, "last card", cardPost(target)?.let { make -> post(make(), limitMs) })

  /** Makes the post of [target]'s card, a new one for each try. */
  private fun cardPost(target: RoomLookTarget): (() -> Flight)? {
    val url = target.url() ?: return null
    val jpeg = card()?.let { RoomLookPicture.of(it) }?.bytes() ?: return null
    return { Flight(call(url, jpeg), picture = false) }
  }

  /** Only a card that was SENT leaves the store and the schedule. */
  private fun settle(target: RoomLookTarget, what: String, sent: RoomLookSent?): RoomLookSent {
    val result = sent ?: RoomLookSent.NO_PICTURE
    log("room picture $what: ${result.code}")
    if (result == RoomLookSent.SENT) {
      due = due - target
      store.cardSettled(target)
    }
    return result
  }

  private fun deliver(post: () -> RoomLookSent): RoomLookDelivery {
    val first = post()
    if (!first.again || hurry || !paused()) return RoomLookDelivery(first)
    val second = post()
    return RoomLookDelivery(second, first.mayHaveArrived || second.mayHaveArrived)
  }

  /** The post is in [flight] before the question, so a permission that ends after a yes still cancels it. */
  private fun post(mine: Flight, limitMs: Long, leftMs: () -> Long = { Long.MAX_VALUE }): RoomLookSent {
    flight = mine
    var asking: ScheduledExecutorService? = null
    try {
      val left = leftMs()
      if (left <= 0) return RoomLookSent.NOT_ALLOWED
      if (!mine.picture && hurry) return RoomLookSent.TIMEOUT
      if (mine.picture) asking = watch(mine, leftMs)
      val result = postOnce(mine.call, minOf(limitMs, left))
      return if (mine.cancelled && result != RoomLookSent.SENT) RoomLookSent.CANCELLED else result
    } finally {
      asking?.shutdown() // its thread ends with the post
      flight = null
    }
  }

  /** Asks about the permission while a picture is on its way, on a thread of its own. Shut it down after the post. */
  private fun watch(post: Flight, leftMs: () -> Long): ScheduledExecutorService {
    val watcher = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, WATCH_THREAD).apply { isDaemon = true } }
    watcher.scheduleWithFixedDelay({
      val left = runCatching(leftMs).onFailure { log("room picture check failed: ${it.javaClass.simpleName}") }.getOrDefault(0L)
      if (left <= 0) cancel(post)
    }, CHECK_EVERY_MS, CHECK_EVERY_MS, TimeUnit.MILLISECONDS)
    return watcher
  }

  private fun call(url: HttpUrl, jpeg: ByteArray): Call = http.newCall(Request.Builder().url(url).post(body(jpeg)).build())

  /** False when the thread was told to stop: then there is no second try. */
  private fun paused(): Boolean = try {
    pause(RETRY_AFTER_MS)
    true
  } catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    false
  }

  private fun postOnce(call: Call, limitMs: Long): RoomLookSent {
    if (limitMs <= 0) return RoomLookSent.TIMEOUT
    call.timeout().timeout(minOf(limitMs, timeoutMs), TimeUnit.MILLISECONDS)
    return try {
      call.execute().use { if (it.isSuccessful) RoomLookSent.SENT else RoomLookSent.REFUSED }
    } catch (e: IOException) {
      outcome(e)
    }
  }

  private fun body(jpeg: ByteArray): RequestBody = Once(MultipartBody.Builder().setType(MultipartBody.FORM)
      .addFormDataPart(FIELD, FILE_NAME, jpeg.toRequestBody(JPEG)).build())

  /** OkHttp repeats a request by itself on "503, Retry-After: 0" unless its body can be written only once. */
  private class Once(private val body: RequestBody) : RequestBody() {
    override fun contentType(): MediaType? = body.contentType()
    override fun contentLength(): Long = body.contentLength()
    override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
    override fun isOneShot(): Boolean = true
  }

  companion object {
    private const val TAG = "HearthpaneRoomLook"
    /** The push camera's default field name. */
    private const val FIELD = "image"
    private const val FILE_NAME = "room.jpg"
    private val JPEG = "image/jpeg".toMediaType()
    const val WATCH_THREAD = "hearthpane-room-look-watch"
    const val TIMEOUT_MS = 15_000L
    const val RETRY_AFTER_MS = 1_000L
    const val CHECK_EVERY_MS = 250L
    const val CARD_AFTER_MS = 2 * 60_000L
    const val CARD_AGAIN_MS = 60_000L
    const val CARD_AGAIN_MAX_MS = 30 * 60_000L
    private const val MAX_DOUBLINGS = 5
    const val LAST_CARDS_WAIT_MS = 10_000L

    /** The wait after the failed try number [attempt]: doubles from [CARD_AGAIN_MS] to [CARD_AGAIN_MAX_MS]. */
    internal fun againMs(attempt: Int): Long =
        minOf(CARD_AGAIN_MS shl (attempt - 1).coerceIn(0, MAX_DOUBLINGS), CARD_AGAIN_MAX_MS)

    private fun nowMs(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    /** [client] with everything that could send a picture somewhere else switched off. Its certificate check stays. */
    internal fun locked(client: OkHttpClient, timeoutMs: Long): OkHttpClient = client.newBuilder()
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .proxy(Proxy.NO_PROXY)
        .cache(null)
        // No idle connection is kept: pictures are minutes apart and a stale one would cost the only retry.
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .build()

    /** The type only; the text can quote the address. */
    internal fun outcome(e: IOException): RoomLookSent = when (e) {
      is SSLHandshakeException, is SSLPeerUnverifiedException -> RoomLookSent.CERTIFICATE
      is ConnectException, is UnknownHostException, is NoRouteToHostException -> RoomLookSent.UNREACHABLE
      is InterruptedIOException -> RoomLookSent.TIMEOUT
      else -> RoomLookSent.NETWORK
    }
  }
}
