/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/** Why Home Assistant can't be used for pictures. [code] is all a log line may say. */
internal enum class RoomLookProblem(val code: String) {
  NOT_CONNECTED("not_connected"),
  /** The saved address starts with http://. */
  NO_HTTPS("no_https"),
  BAD_ADDRESS("bad_address"),
  /** This Portal doesn't trust the certificate for that address. */
  CERTIFICATE("certificate"),
  UNREACHABLE("unreachable"),
  TOKEN_REFUSED("token_refused"),
  BAD_ANSWER("bad_answer"),
}

internal sealed interface RoomLookAnswer {
  /** [toString] is redacted: it may name people. */
  class Text(val text: String) : RoomLookAnswer { override fun toString(): String = "Text(hidden)" }
  data class Failed(val why: RoomLookProblem) : RoomLookAnswer
}

/**
 * Questions to Home Assistant for the room picture, under the same rules as [RoomLookSender]'s posts: HTTPS only, the
 * system's certificate check, no redirects, no proxy. So the token never leaves for anywhere else. Nothing here logs.
 */
internal class RoomLookHa(client: OkHttpClient = OkHttpClient(), private val timeoutMs: Long = RoomLookSender.TIMEOUT_MS) {
  /** The time limit covers a socket only until it is open; from then on the pings notice a dead one. */
  private val http = RoomLookSender.locked(client, timeoutMs).newBuilder().pingInterval(PING_S, TimeUnit.SECONDS).build()

  /** GET [path]. Blocks. [onCall] gets the call before it starts, so it can be cancelled. */
  fun get(target: RoomLookTarget, token: String, path: String, onCall: (Call) -> Unit = {}): RoomLookAnswer {
    val url = target.api(path) ?: return RoomLookAnswer.Failed(RoomLookProblem.BAD_ADDRESS)
    val request = try {
      Request.Builder().url(url).header("Authorization", "Bearer $token").build()
    } catch (_: IllegalArgumentException) {
      return RoomLookAnswer.Failed(RoomLookProblem.TOKEN_REFUSED) // no token has such characters
    }
    return try {
      http.newCall(request).also(onCall).execute().use(::answer)
    } catch (e: IOException) {
      RoomLookAnswer.Failed(problem(e))
    }
  }

  private fun answer(r: Response): RoomLookAnswer = when {
    r.isSuccessful -> RoomLookAnswer.Text(r.body?.string().orEmpty())
    r.code == UNAUTHORIZED || r.code == FORBIDDEN -> RoomLookAnswer.Failed(RoomLookProblem.TOKEN_REFUSED)
    else -> RoomLookAnswer.Failed(RoomLookProblem.BAD_ANSWER)
  }

  /** Opens Home Assistant's websocket; null for an unusable address. Whoever opened it must cancel it. */
  fun socket(target: RoomLookTarget, listener: WebSocketListener): WebSocket? =
      target.api("api/websocket")?.let { http.newWebSocket(Request.Builder().url(it).build(), listener) }

  /** The id of the user [token] belongs to. Blocks. */
  fun tokenUser(target: RoomLookTarget, token: String): RoomLookAnswer {
    val asking = TokenUser(token)
    val socket = socket(target, asking) ?: return RoomLookAnswer.Failed(RoomLookProblem.BAD_ADDRESS)
    return try {
      asking.answer.get(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (_: TimeoutException) {
      RoomLookAnswer.Failed(RoomLookProblem.UNREACHABLE)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      RoomLookAnswer.Failed(RoomLookProblem.UNREACHABLE)
    } finally {
      socket.cancel()
    }
  }

  /** Signs in, asks "who am I" and is done. The first answer counts. */
  private class TokenUser(private val token: String) : WebSocketListener() {
    val answer = CompletableFuture<RoomLookAnswer>()

    override fun onMessage(webSocket: WebSocket, text: String) {
      val msg = runCatching { JSONObject(text) }.getOrNull() ?: return failed(RoomLookProblem.BAD_ANSWER)
      when (msg.optString("type")) {
        "auth_required" -> webSocket.send(JSONObject().put("type", "auth").put("access_token", token).toString())
        "auth_ok" -> webSocket.send(JSONObject().put("id", 1).put("type", "auth/current_user").toString())
        "auth_invalid" -> failed(RoomLookProblem.TOKEN_REFUSED)
        "result" -> result(msg)
      }
    }

    private fun result(msg: JSONObject) {
      val id = msg.optJSONObject("result")?.optString("id").orEmpty()
      if (id.isEmpty()) failed(RoomLookProblem.BAD_ANSWER) else answer.complete(RoomLookAnswer.Text(id))
    }

    private fun failed(why: RoomLookProblem) { answer.complete(RoomLookAnswer.Failed(why)) }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = failed(RoomLookProblem.BAD_ANSWER)

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = failed(problem(t))
  }

  companion object {
    private const val PING_S = 30L
    private const val UNAUTHORIZED = 401
    private const val FORBIDDEN = 403

    /** By its type only; the text can quote the address. */
    internal fun problem(t: Throwable): RoomLookProblem =
        if (t is IOException && RoomLookSender.outcome(t) == RoomLookSent.CERTIFICATE) RoomLookProblem.CERTIFICATE
        else RoomLookProblem.UNREACHABLE
  }
}
