/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONArray
import org.json.JSONObject

/**
 * The real Control Center alert [ControlCenterBanners] holds through an accessibility unbind
 * ([OverlayHold]): the alert and whether it takes over the screen. Previews are never held.
 */
internal object CcBannerHold {
  const val SLOT = "cc"
  private const val MAX_TEXT = 160
  private const val MAX_ID = 200

  /** [earlier]: criticals a newer one replaced before anybody answered them, oldest first. */
  data class Entry(val alert: CcAlert, val takeover: Boolean, val earlier: List<CcAlert> = emptyList())
  private const val MAX_EARLIER = 5

  /** The entry for [alert] arriving over [held]. A newer reading of the same sensor replaces the old one. */
  fun arriving(held: Entry?, alert: CcAlert, takeover: Boolean): Entry {
    if (!takeover || held?.takeover != true) return Entry(alert, takeover)
    return Entry(alert, true, (held.earlier + held.alert).filterNot { it.entityId == alert.entityId }.takeLast(MAX_EARLIER))
  }

  /** What shows once [entry] was answered or ran out: the newest earlier critical that isn't [over]; null for none. */
  fun following(entry: Entry?, over: (CcAlert) -> Boolean): Entry? {
    val left = entry?.earlier.orEmpty().filterNot(over)
    return left.lastOrNull()?.let { Entry(it, true, left.dropLast(1)) }
  }

  /**
   * [alert] needs no more showing: its sensor is known to be clear, or it was dismissed in the Control Center. A lost
   * connection, or a sensor that stopped answering, proves nothing: the alert counts as still on.
   */
  fun over(alert: CcAlert, live: Boolean, entity: CcEntity?, dismissed: Boolean): Boolean =
      dismissed || (live && entity != null && !entity.unavailable && entity.state != "on")

  /** What owns the banner slot for [CcBannerSlot]: a held real alert (showing or parked) first, else what is drawn. */
  fun slot(hold: OverlayHold<Entry>, drawn: CcBannerSlot.Showing?): CcBannerSlot.Showing? =
      hold.held?.let { CcBannerSlot.Showing(it.payload.alert.severity, preview = false) } ?: drawn

  fun encode(e: Entry): JSONObject = encode(e.alert).put("takeover", e.takeover)
      .put("earlier", JSONArray().apply { e.earlier.forEach { put(encode(it)) } })

  private fun encode(a: CcAlert): JSONObject = JSONObject()
      .put("id", a.id.take(MAX_ID)).put("severity", a.severity.name).put("kind", a.kind.name)
      .put("entity", a.entityId.take(MAX_ID)).put("title", a.title.take(MAX_TEXT))
      .put("body", a.body.take(MAX_TEXT)).put("since", a.since).put("action", a.action.name)
      .put("cls", a.deviceClass ?: JSONObject.NULL)

  /** Null for anything malformed, and for a preview (never held, so never restored). */
  fun decode(o: JSONObject?): Entry? {
    val alert = decodeAlert(o) ?: return null
    val earlier = o?.optJSONArray("earlier")
    return Entry(alert, o?.optBoolean("takeover") == true,
        (0 until (earlier?.length() ?: 0)).mapNotNull { decodeAlert(earlier?.optJSONObject(it)) }.takeLast(MAX_EARLIER))
  }

  private fun decodeAlert(o: JSONObject?): CcAlert? {
    if (o == null) return null
    val id = o.optString("id").takeIf { it.isNotBlank() && it.length <= MAX_ID } ?: return null
    val severity = enumOrNull<CcSeverity>(o.optString("severity")) ?: return null
    val kind = enumOrNull<CcKind>(o.optString("kind")) ?: return null
    val action = enumOrNull<CcAlertAction>(o.optString("action")) ?: return null
    val title = o.optString("title").take(MAX_TEXT).ifBlank { return null }
    val cls = if (o.isNull("cls")) null else o.optString("cls").takeIf { it.isNotBlank() && it.length <= MAX_TEXT }
    val alert = CcAlert(id, severity, kind, o.optString("entity").take(MAX_ID), title, o.optString("body").take(MAX_TEXT),
        o.optLong("since"), action, cls)
    return alert.takeUnless(CcBannerPreview::isPreview)
  }

  private inline fun <reified E : Enum<E>> enumOrNull(name: String): E? = enumValues<E>().firstOrNull { it.name == name }
}
