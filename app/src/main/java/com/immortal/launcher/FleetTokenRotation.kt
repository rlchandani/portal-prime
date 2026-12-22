/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.SharedPreferences
import com.immortal.launcher.FleetReply.err
import com.immortal.launcher.FleetReply.json
import com.immortal.launcher.FleetReply.ok
import java.security.SecureRandom

/**
 * Replaces the fleet token without ever leaving the operator with none that works.
 *
 * `begin` (old token) stores a pending token and returns it once; the old one stays the only
 * credential for everything else. `confirm` accepts only the pending token, which proves the
 * operator has it, and one preferences commit then makes it current. A crash therefore leaves
 * either the old token working or the new one, and the operator holds both. Nothing here runs by
 * itself: updates, restarts and manifest clean-up never rotate. Tokens are never logged.
 */
internal class FleetTokenRotation(
    private val prefs: () -> SharedPreferences,
    private val currentToken: () -> String,
    private val newToken: () -> String = ::randomToken,
    /** Called after a rotation with the retired token, to drop an external copy of it. */
    private val onRotated: (String) -> Unit = {},
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = FleetHttpServer::monotonicMs,
) {
  private val begins = ArrayDeque<Long>()

  /** `POST /token/rotate/begin`; [FleetRouter] has already checked the current token. */
  fun begin(): FleetHttpServer.Response = synchronized(LOCK) {
    val now = monotonicMs()
    while (begins.isNotEmpty() && now - begins.first() >= BEGIN_WINDOW_MS) begins.removeFirst()
    if (begins.size >= MAX_BEGINS) {
      val wait = (BEGIN_WINDOW_MS - (now - begins.first()) + 999) / 1_000
      return FleetHttpServer.Response.json(429, err("rotation_rate_limited").put("retryAfterSec", wait).toString(),
          mapOf("Retry-After" to wait.toString()))
    }
    begins.addLast(now)
    currentToken() // make sure the old token is stored before a second one exists
    val fresh = newToken()
    val saved = prefs().edit().putString(PENDING, fresh).putLong(PENDING_SINCE, wallMs()).commit()
    if (!saved) {
      dropPending()
      return json(503, err("token_storage_failed"))
    }
    FleetHttpServer.Response.json(200,
        ok().put("token", fresh).put("expiresInSec", PENDING_MS / 1_000).toString(), NO_STORE)
  }

  /** `POST /token/rotate/confirm`: does its own check, because only the pending token may pass. */
  fun confirm(authorization: String?): FleetHttpServer.Response = synchronized(LOCK) {
    val pending = pending()
    if (pending == null || !FleetAuth.authorized(authorization, pending)) {
      val old = currentToken()
      if (!FleetAuth.authorized(authorization, old)) return json(401, err("unauthorized"))
      // Also the answer when a confirm is repeated after its reply was lost: this token is current.
      return json(409, err(if (pending == null) "no_pending_token" else "new_token_required"))
    }
    val old = currentToken()
    val since = prefs().getLong(PENDING_SINCE, 0L)
    val due = prefs().getBoolean(ROTATION_DUE, false)
    val saved = prefs().edit().putString(TOKEN, pending).remove(PENDING).remove(PENDING_SINCE)
        .remove(ROTATION_DUE).commit()
    if (!saved) {
      // Memory changed but the disk did not: go back, so this process and a restart agree.
      prefs().edit().putString(TOKEN, old).putString(PENDING, pending).putLong(PENDING_SINCE, since)
          .putBoolean(ROTATION_DUE, due).apply()
      return json(503, err("token_storage_failed"))
    }
    runCatching { onRotated(old) }
    json(200, ok().put("rotated", true))
  }

  private fun pending(): String? {
    val token = prefs().getString(PENDING, null)?.takeIf { it.isNotBlank() } ?: return null
    // A clock that went backwards ends it too; the old token still works, so expiring is safe.
    if (wallMs() - prefs().getLong(PENDING_SINCE, 0L) in 0 until PENDING_MS) return token
    dropPending()
    return null
  }

  private fun dropPending() = prefs().edit().remove(PENDING).remove(PENDING_SINCE).apply()

  companion object {
    const val BEGIN_PATH = "/token/rotate/begin"
    const val CONFIRM_PATH = "/token/rotate/confirm"
    const val PENDING_MS = 10 * 60_000L
    const val BEGIN_WINDOW_MS = 10 * 60_000L
    const val MAX_BEGINS = 5

    const val TOKEN = "token"
    const val PENDING = "token_pending"
    const val PENDING_SINCE = "token_pending_since"
    /** The token has been in shared storage, where other apps could read it. */
    const val ROTATION_DUE = "token_rotation_due"

    private val NO_STORE = mapOf("Cache-Control" to "no-store")
    private val LOCK = Any()

    fun randomToken(): String {
      val bytes = ByteArray(16)
      SecureRandom().nextBytes(bytes)
      return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
  }
}
