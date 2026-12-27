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
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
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
}

/**
 * Posts one picture to Home Assistant's push camera: HTTPS only, the system's certificate check, no redirects, no
 * proxy, one retry; then wipes it. Two minutes later it posts a "No current picture" card, because Home Assistant
 * shows the last picture until another one arrives. Neither the address, the webhook id nor an exception's text (it
 * can quote both) is ever logged.
 *
 * [send] blocks: call it from a worker thread. [later] runs a task after a delay, also on a worker thread.
 */
internal class RoomLookSender(
    private val later: (delayMs: Long, task: () -> Unit) -> Unit,
    /** A card is due (true) or no longer (false): kept in [RoomLookState.cardOwed] so a restart doesn't lose it. */
    private val owed: (Boolean) -> Unit,
    private val card: () -> ByteArray? = RoomLookCard::render,
    client: OkHttpClient = OkHttpClient(),
    timeoutMs: Long = TIMEOUT_MS,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val log: (String) -> Unit = { Log.i(TAG, it) },
) {
  private val http = locked(client, timeoutMs)
  /** One post at a time, so a card can't overtake the next picture. Also guards [due]. */
  private val io = Any()
  /** The card that is due, by identity. A newer picture replaces it. */
  private var due: Any? = null

  /** Sends [picture] and wipes it, however this ends. */
  fun send(target: RoomLookTarget, picture: RoomLookPicture): RoomLookSent = try {
    synchronized(io) { sendNow(target, picture) }.also { log("room picture: ${it.code}") }
  } finally {
    picture.wipe()
  }

  /** After a restart with [RoomLookState.cardOwed]: Home Assistant may still be showing the room. */
  fun sendOwedCard(target: RoomLookTarget) = synchronized(io) { scheduleCard(target, 0L) }

  private fun sendNow(target: RoomLookTarget, picture: RoomLookPicture): RoomLookSent {
    val url = target.url() ?: return RoomLookSent.BAD_ADDRESS
    val jpeg = picture.bytes() ?: return RoomLookSent.NO_PICTURE
    owed(true) // before the post: a crash in between must not leave the picture up
    val delivery = deliver(url, jpeg)
    if (delivery.mayHaveArrived) scheduleCard(target, CARD_AFTER_MS)
    else if (due == null) owed(false) // nothing left the Portal, and no earlier picture is waiting for its card
    return delivery.result
  }

  private fun scheduleCard(target: RoomLookTarget, delayMs: Long) {
    val token = Any()
    due = token
    later(delayMs) { sendCard(target, token, 1) }
  }

  /** Tries again for a while: until it arrives, the room stays on someone's dashboard. */
  private fun sendCard(target: RoomLookTarget, token: Any, attempt: Int) {
    synchronized(io) {
      if (due !== token) return
      val url = target.url()
      val jpeg = card()?.let { RoomLookPicture.of(it) }?.bytes()
      val result = if (url == null || jpeg == null) RoomLookSent.NO_PICTURE else deliver(url, jpeg).result
      log("room picture card: ${result.code}")
      if (result == RoomLookSent.SENT) {
        due = null
        owed(false)
        return
      }
    }
    if (attempt < CARD_ATTEMPTS) later(CARD_AGAIN_MS) { sendCard(target, token, attempt + 1) }
  }

  private class Delivery(val result: RoomLookSent, val mayHaveArrived: Boolean)

  private fun deliver(url: HttpUrl, jpeg: ByteArray): Delivery {
    val first = post(url, jpeg)
    if (!first.again || !paused()) return Delivery(first, first.mayHaveArrived)
    val second = post(url, jpeg)
    return Delivery(second, first.mayHaveArrived || second.mayHaveArrived)
  }

  /** False when the thread was told to stop: then there is no second try. */
  private fun paused(): Boolean = try {
    pause(RETRY_AFTER_MS)
    true
  } catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    false
  }

  private fun post(url: HttpUrl, jpeg: ByteArray): RoomLookSent = try {
    http.newCall(Request.Builder().url(url).post(body(jpeg)).build()).execute().use {
      if (it.isSuccessful) RoomLookSent.SENT else RoomLookSent.REFUSED
    }
  } catch (e: IOException) {
    outcome(e)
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
    const val TIMEOUT_MS = 15_000L
    const val RETRY_AFTER_MS = 1_000L
    const val CARD_AFTER_MS = 2 * 60_000L
    const val CARD_AGAIN_MS = 60_000L
    const val CARD_ATTEMPTS = 30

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
