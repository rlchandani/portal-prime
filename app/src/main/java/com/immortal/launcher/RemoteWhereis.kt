/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

/**
 * `POST /remote/whereis`: lets a paired phone recognise this Portal at a new address (after a router change) before it
 * sends its token there. Both sides prove that they know the pairing's token; neither sends it.
 *
 * The proofs name the address the phone is calling, and this side takes that from its own end of the connection. A
 * device that poses as this Portal and passes the question on therefore gets nothing: the address in it is not ours.
 *
 * Whoever can't prove a pairing gets the 404 of a path that doesn't exist, like from an older Portal.
 * The phone's half is `PortalAddressProof` in Portal Toolkit; both are pinned by the same known answer.
 */
internal object RemoteWhereis {
  const val PATH = "/remote/whereis"
  const val MAX_BODY = 512
  private const val LABEL = "hearthpane-where-v1"
  private val NONCE = Regex("^[0-9a-f]{32}$")
  private val PROOF = Regex("^[0-9a-f]{64}$")

  /**
   * The answer, or null for the plain 404: also for a wrong method, a body that is too large or never ends, and a store
   * that can't be read. Each answer of its own would tell a stranger something.
   */
  fun answer(context: Context, req: FleetHttpServer.Request): JSONObject? = runCatching { prove(context, req) }.getOrNull()

  private fun prove(context: Context, req: FleetHttpServer.Request): JSONObject? {
    if (!RemotePairing.isEnabled(context)) return null
    if (req.method != "POST" || req.contentLength !in 1..MAX_BODY || req.localAddress.isEmpty()) return null
    if (!RemotePairGate.allowed(req.header("content-type"), req.header("origin"))) return null
    val body = JSONObject(req.bodyText(MAX_BODY))
    val nonce = (body.opt("n") as? String)?.takeIf(NONCE::matches) ?: return null
    val ask = (body.opt("ask") as? String)?.takeIf(PROOF::matches) ?: return null
    val token = RemotePairing.sessionMatching(context) { matches(ask, askProof(it, nonce, req.localAddress, req.localPort)) } ?: return null
    val id = RemoteCompanionStore.id(context)
    return JSONObject().put("ok", true).put("id", id)
        .put("here", hereProof(token, nonce, req.localAddress, req.localPort, id))
  }

  /** Token as UTF-8, [host] as plain dotted IPv4, [port] in decimal. */
  fun askProof(token: String, nonce: String, host: String, port: Int): String =
      hex(hmac(key(token), "ask|$nonce|$host|$port"))

  fun hereProof(token: String, nonce: String, host: String, port: Int, id: String): String =
      hex(hmac(key(token), "here|$nonce|$host|$port|$id"))

  private fun matches(given: String, expected: String): Boolean =
      MessageDigest.isEqual(given.toByteArray(Charsets.US_ASCII), expected.toByteArray(Charsets.US_ASCII))

  private fun key(token: String): ByteArray = hmac(token.toByteArray(Charsets.UTF_8), LABEL)

  private fun hmac(key: ByteArray, text: String): ByteArray =
      Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(text.toByteArray(Charsets.UTF_8))

  private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
