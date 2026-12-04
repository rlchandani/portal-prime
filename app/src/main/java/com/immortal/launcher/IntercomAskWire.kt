/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject

/**
 * Bodies of the Intercom "ask to listen" [HouseholdBus] messages (owner-approved 2026-12-04: Listen
 * asks the other room, which allows or declines within a minute). The bus already verifies the
 * household signature, freshness and replay; every field is still treated as untrusted, and anything
 * malformed decodes to null and is dropped. The bus broadcasts, so each body names its one recipient.
 */
internal object IntercomAskWire {
  const val REQUEST = "listen_req"
  const val ANSWER = "listen_ans"
  const val END = "listen_end"

  /** A Portal asking [to] to broadcast its room to [from]. */
  data class Request(val sid: String, val from: String, val fromName: String, val to: String) {
    fun isFor(deviceId: String) = to == deviceId
  }

  /** The asked room's answer: SEEN when the dialog is up, then ALLOW / DECLINE, or why it can't. */
  data class Answer(val sid: String, val to: String, val kind: Kind, val fromName: String) {
    enum class Kind(val wire: String) { SEEN("seen"), ALLOW("allow"), DECLINE("decline"), BUSY("busy"), NO_MIC("nomic") }
  }

  /** Either side ending a request or a session: the asker cancelled, the minute ran out, or Stop. */
  data class End(val sid: String, val to: String, val why: Why) {
    enum class Why(val wire: String) { CANCELLED("cancelled"), TIMEOUT("timeout"), STOPPED("stopped") }
  }

  fun encode(r: Request): JSONObject = JSONObject().put("s", r.sid).put("rt", r.from).put("fn", r.fromName).put("to", r.to)
  fun encode(a: Answer): JSONObject = JSONObject().put("s", a.sid).put("to", a.to).put("a", a.kind.wire).put("fn", a.fromName)
  fun encode(e: End): JSONObject = JSONObject().put("s", e.sid).put("to", e.to).put("w", e.why.wire)

  fun decodeRequest(b: JSONObject): Request? {
    val sid = b.optString("s").takeIf(DinnerWire::isSendId) ?: return null
    val from = b.optString("rt").takeIf(DinnerWire::isDeviceId) ?: return null
    val to = b.optString("to").takeIf(DinnerWire::isDeviceId) ?: return null
    val name = DinnerWire.cleanName(b.optString("fn")) ?: return null
    return Request(sid, from, name, to)
  }

  fun decodeAnswer(b: JSONObject): Answer? {
    val sid = b.optString("s").takeIf(DinnerWire::isSendId) ?: return null
    val to = b.optString("to").takeIf(DinnerWire::isDeviceId) ?: return null
    val kind = Answer.Kind.entries.firstOrNull { it.wire == b.optString("a") } ?: return null
    val name = DinnerWire.cleanName(b.optString("fn")) ?: return null
    return Answer(sid, to, kind, name)
  }

  fun decodeEnd(b: JSONObject): End? {
    val sid = b.optString("s").takeIf(DinnerWire::isSendId) ?: return null
    val to = b.optString("to").takeIf(DinnerWire::isDeviceId) ?: return null
    val why = End.Why.entries.firstOrNull { it.wire == b.optString("w") } ?: return null
    return End(sid, to, why)
  }
}
