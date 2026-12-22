/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.FleetReply.err
import com.immortal.launcher.FleetReply.json
import org.json.JSONObject

internal interface FleetNotify {
  fun notify(spec: NotifyPayload): NotifyResult
  /** Whether this Portal can show and speak. Makes no sound. */
  fun notifyStatus(): JSONObject
}

/**
 * `POST /notify`: the MQTT notify payload for a Portal without a broker, answered with what was really
 * done. `GET /notify` says whether it can speak. Pure: the effects come in through [FleetNotify].
 */
internal class FleetNotifyApi(private val notify: FleetNotify) {
  fun handle(req: FleetHttpServer.Request): FleetHttpServer.Response = when (req.method) {
    "GET" -> json(200, notify.notifyStatus())
    "POST" -> post(req)
    else -> FleetReply.methodNotAllowed()
  }

  private fun post(req: FleetHttpServer.Request): FleetHttpServer.Response {
    val body = req.bodyText()
    if (FleetReply.parseJson(body) == null) return json(400, err("bad_json"))
    val spec = NotifyPayload.parse(body) ?: return json(400, err("empty_payload"))
    val result = notify.notify(spec)
    return json(if (result.delivered) 200 else 409, result.json())
  }
}
