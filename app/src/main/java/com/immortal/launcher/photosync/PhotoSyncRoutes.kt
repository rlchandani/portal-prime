/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.photosync

import android.content.Context
import com.immortal.launcher.CallMessageCrypto
import com.immortal.launcher.FleetHttpServer
import com.immortal.launcher.HouseholdKey
import com.immortal.launcher.HouseholdMessage
import com.immortal.launcher.HouseholdSeal
import com.immortal.launcher.PeerRequestGate
import com.immortal.launcher.RemoteCompanionStore
import com.immortal.launcher.RemoteFeatureRoutes
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * The two Portal-to-Portal photo sync routes. Both answer only a household-signed request (the
 * header is checked before the body is read), only while photo sync is on here, and only LAN
 * callers reach them at all (FleetHttpServer). Nothing here writes to disk: a Portal only
 * changes its own album by its own decision, in [PhotoSync].
 */
internal object PhotoSyncRoutes {
  private const val MAX_EXCHANGE_BODY = 1_536 * 1024 // a sealed 2 000-photo index fits
  private const val MAX_FETCH_BODY = 256
  private const val MAX_CONCURRENT_SENDS = 2
  private val replay = HouseholdMessage.ReplayGuard()
  private val sending = AtomicInteger(0)

  /** The household key when [req] may proceed to its body; null to deny (see [denied]). */
  private fun gate(context: Context, req: FleetHttpServer.Request, type: String, maxBody: Int): ByteArray? {
    if (req.method != "POST" || req.contentLength !in 1..maxBody) return null
    if (!PhotoSync.enabled(context)) return null
    val key = HouseholdKey.get(context) ?: return null
    return key.takeIf { PeerRequestGate.admits(req.header(PhotoSyncWire.HEADER), type, it, System.currentTimeMillis()) }
  }

  private fun denied(req: FleetHttpServer.Request, context: Context): FleetHttpServer.Response = when {
    req.method != "POST" -> error(405, "method_not_allowed")
    req.contentLength <= 0 || req.contentLength > MAX_EXCHANGE_BODY -> error(413, "body_too_large")
    !PhotoSync.enabled(context) -> error(409, "photo_sync_off")
    HouseholdKey.get(context) == null -> error(503, "no_household_key")
    else -> error(401, "unauthorized")
  }

  /** POST [PhotoSyncWire.EXCHANGE_PATH]: sealed index in, our sealed index out (signed). */
  fun exchange(context: Context, req: FleetHttpServer.Request): FleetHttpServer.Response {
    val key = gate(context, req, PhotoSyncWire.EXCHANGE_TYPE, MAX_EXCHANGE_BODY) ?: return denied(req, context)
    val text = try { req.bodyText(MAX_EXCHANGE_BODY) } catch (e: Exception) {
      return FleetHttpServer.requestBodyError(e) ?: error(400, "bad_body")
    }
    val caller = PhotoSyncWire.verifyRequest(req.header(PhotoSyncWire.HEADER), PhotoSyncWire.EXCHANGE_TYPE, text, key,
        System.currentTimeMillis(), replay, RemoteCompanionStore.cachedId(context)) ?: return error(401, "unauthorized")
    val body = runCatching { JSONObject(text) }.getOrNull() ?: return error(400, "bad_body")
    val plain = PhotoSyncWire.SEAL.open(key, caller.nonce, HouseholdSeal.REQUEST, body.optString("sealed")) ?: return error(400, "bad_seal")
    val theirs = runCatching { JSONObject(plain) }.getOrNull() ?: return error(400, "bad_index")
    val reply = PhotoSync.onExchange(context, caller.from, theirs) ?: return error(409, "unavailable")
    val payload = JSONObject().put("sealed", PhotoSyncWire.SEAL.seal(key, caller.nonce, HouseholdSeal.RESPONSE, reply.toString())).toString()
    return RemoteFeatureRoutes.json(200, JSONObject().put("payload", payload).put("sig", PhotoSyncWire.signReply(key, caller.nonce, payload)))
  }

  /**
   * POST [PhotoSyncWire.FETCH_PATH] `{"h": hash}`: the photo's bytes sealed in 64 KiB AES-GCM chunks
   * under a key bound to the hash and this request's nonce. The receiver also checks the SHA-256.
   */
  fun fetch(context: Context, req: FleetHttpServer.Request): FleetHttpServer.Response {
    val key = gate(context, req, PhotoSyncWire.FETCH_TYPE, MAX_FETCH_BODY) ?: return denied(req, context)
    val text = try { req.bodyText(MAX_FETCH_BODY) } catch (e: Exception) {
      return FleetHttpServer.requestBodyError(e) ?: error(400, "bad_body")
    }
    val caller = PhotoSyncWire.verifyRequest(req.header(PhotoSyncWire.HEADER), PhotoSyncWire.FETCH_TYPE, text, key,
        System.currentTimeMillis(), replay, RemoteCompanionStore.cachedId(context)) ?: return error(401, "unauthorized")
    val hash = runCatching { JSONObject(text).getString("h") }.getOrNull()?.takeIf(PhotoSyncIndex::validHash)
        ?: return error(400, "bad_hash")
    val file = PhotoSync.fileFor(context, hash) ?: return error(404, "not_here")
    if (sending.incrementAndGet() > MAX_CONCURRENT_SENDS) { sending.decrementAndGet(); return error(503, "busy") }
    val input = runCatching { file.inputStream() }.getOrElse { sending.decrementAndGet(); return error(404, "not_here") }
    val size = file.length()
    val sealedKey = PhotoSyncWire.transferKey(key, hash, caller.nonce)
    return FleetHttpServer.Response.stream(200, "application/octet-stream", CallMessageCrypto.sealedLength(size),
        onClose = { runCatching { input.close() }; sending.decrementAndGet() }) { out ->
      CallMessageCrypto.seal(sealedKey, hash, input, size, out)
    }
  }

  private fun error(status: Int, code: String) = RemoteFeatureRoutes.json(status, RemoteFeatureRoutes.error(code))
}
