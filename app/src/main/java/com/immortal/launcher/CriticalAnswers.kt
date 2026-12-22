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
import org.json.JSONObject

/**
 * "I'm on it" counts for the whole house: a critical alert answered on one Portal doesn't come back on another
 * (`cc_alert_answer`). Ids are the same on every Portal (sensor and when it started), so a new alarm is never affected.
 */
internal object CriticalAnswers {
  const val TYPE = "cc_alert_answer"
  private const val MAX_ID = 200
  private const val MAX_KEPT = 32
  private const val AGAIN_MS = 4_000L
  private val main by lazy { Handler(Looper.getMainLooper()) }
  /** A message being read out or played has no card to tap while the alert is up, so answering silences it. */
  internal var silenceMessages: () -> Unit = { SoundPlayer.release(); SpokenAnnouncements.stopIfAny() }
  @Volatile private var ids: List<String> = emptyList()

  fun install() = HouseholdBus.register(TYPE) { _, message -> decode(message.body)?.let(::note) }

  /** Answered here. An operator's test alert stays on this Portal. */
  fun answer(context: Context, alert: CcAlert) {
    note(alert.id)
    silenceMessages()
    if (alert.id.startsWith("test:")) return
    val body = encode(alert)
    HouseholdBus.send(context, TYPE, body)
    main.postDelayed({ HouseholdBus.send(context, TYPE, body) }, AGAIN_MS) // one lost packet must not bring it back
  }

  fun answered(id: String): Boolean = id in ids

  @Synchronized internal fun note(id: String) { ids = (ids - id + id).takeLast(MAX_KEPT) }

  fun encode(alert: CcAlert): JSONObject = JSONObject().put("id", alert.id.take(MAX_ID)).put("entity", alert.entityId.take(MAX_ID))
  fun decode(body: JSONObject): String? = body.optString("id").takeIf { it.isNotBlank() && it.length <= MAX_ID }
}
