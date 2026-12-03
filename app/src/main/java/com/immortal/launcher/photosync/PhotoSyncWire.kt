/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.photosync

import com.immortal.launcher.HouseholdKey
import com.immortal.launcher.HouseholdListPeerAuth
import com.immortal.launcher.HouseholdMessage
import com.immortal.launcher.HouseholdSeal
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Photo sync's wire contract, on the household key like every Portal-to-Portal feature:
 * - [SIGNAL_TYPE] on the HouseholdBus announces this Portal's index digest, LAN address and port.
 * - [EXCHANGE_TYPE] / [FETCH_TYPE] sign the HTTP request header of the two peer routes; the header
 *   pins the SHA-256 of the request body and is checked before any body is read.
 * - Replies are signed (exchange) or sealed (fetch) against the request nonce, so a reply can only
 *   come from a Portal holding the key and cannot be replayed into another request.
 * Every label here is distinct from the other household features (domain separation).
 */
internal object PhotoSyncWire {
  const val HEADER = "x-immortal-household"
  const val SIGNAL_TYPE = "photos_rev"
  const val EXCHANGE_TYPE = "photo_sync"
  const val FETCH_TYPE = "photo_fetch"
  const val EXCHANGE_PATH = "/remote/photopeer"
  const val FETCH_PATH = "/remote/photofetch"
  private val DIGEST = Regex("^[0-9a-f]{12}$")
  /** The largest sealed index, as hex (2 000 photos and 2 000 tombstones fit with room to spare). */
  const val MAX_SEALED_HEX = 1_400 * 1024
  /** Seals the index exchange; its own label and AAD so no other feature's sealed text opens here. */
  val SEAL = HouseholdSeal("hearthpane-photosync-seal|v1", "hearthpane-photosync", MAX_SEALED_HEX)

  data class Signal(val digest: String, val host: String, val port: Int, val count: Int)
  data class Caller(val from: String, val nonce: String)

  fun signalBody(s: Signal): JSONObject =
      JSONObject().put("d", s.digest).put("h", s.host).put("p", s.port).put("n", s.count)

  /** The signal if it names a well-formed digest, a private (RFC 1918) IPv4 address and a port. */
  fun parseSignal(body: JSONObject): Signal? {
    val d = (body.opt("d") as? String)?.takeIf(DIGEST::matches) ?: return null
    val h = (body.opt("h") as? String)?.takeIf(HouseholdListPeerAuth::isPrivateLan) ?: return null
    val p = (body.opt("p") as? Number)?.toInt()?.takeIf { it in 1..65535 } ?: return null
    val n = (body.opt("n") as? Number)?.toInt()?.takeIf { it in 0..PhotoSyncIndex.MAX_ENTRIES } ?: return null
    return Signal(d, h, p, n)
  }

  fun requestHeader(key: ByteArray, type: String, from: String, nonce: String, ts: Long, body: String): String? =
      HouseholdMessage.encodeOrNull(HouseholdMessage(type, from, ts, nonce, JSONObject().put("s", sha256(body))), key)

  /** The verified caller of a [type] request, or null for a missing/forged/stale/replayed header or a swapped body. */
  fun verifyRequest(header: String?, type: String, body: String, key: ByteArray, nowMs: Long,
                    replay: HouseholdMessage.ReplayGuard, self: String?): Caller? {
    if (header == null) return null
    val msg = HouseholdMessage.decode(header, key, nowMs, replay) ?: return null
    if (msg.type != type || msg.from == self) return null
    val pinned = msg.body.opt("s") as? String ?: return null
    if (!MessageDigest.isEqual(pinned.toByteArray(), sha256(body).toByteArray())) return null
    return Caller(msg.from, msg.nonce)
  }

  fun signReply(key: ByteArray, nonce: String, body: String): String = hmacHex(key, "photo_sync_reply|$nonce|$body")
  fun verifyReply(key: ByteArray, nonce: String, body: String, sig: String?): Boolean =
      sig != null && MessageDigest.isEqual(sig.toByteArray(), signReply(key, nonce, body).toByteArray())

  /**
   * The AES-GCM key one photo transfer is sealed under: bound to the household key, the photo's
   * hash and the fetch request's nonce, so each transfer has its own key and cannot be replayed.
   */
  fun transferKey(householdKey: ByteArray, hash: String, nonce: String): ByteArray =
      hmac(householdKey, "hearthpane-photosync|$hash|$nonce")

  fun newNonce(random: java.security.SecureRandom): String = ByteArray(12).also(random::nextBytes).let(HouseholdKey::toHex)

  private fun sha256(text: String): String =
      MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
  private fun hmac(key: ByteArray, text: String): ByteArray =
      Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(text.toByteArray(Charsets.UTF_8))
  private fun hmacHex(key: ByteArray, text: String): String = hmac(key, text).joinToString("") { "%02x".format(it) }
}
