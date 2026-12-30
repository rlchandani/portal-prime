/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject

internal enum class OtaPhase(val wire: String) {
  IDLE("idle"),
  CHECKING("checking"),
  UP_TO_DATE("up_to_date"),
  AVAILABLE("available"),
  DOWNLOADING("downloading"),
  INSTALLING("installing"),
  FAILED("failed"),
}

/** Immutable snapshot of the updater, shared by Settings, `/update/ota` and `/remote/ota`. */
internal data class OtaState(
    val installedVersionCode: Long = 0,
    val installedVersionName: String = "",
    val phase: OtaPhase = OtaPhase.IDLE,
    val available: OtaManifest? = null,
    /** Wall-clock time of the last completed check. */
    val lastCheckAtMs: Long? = null,
    val error: OtaError? = null,
    val waitingFor: OtaWait? = null,
    val devMode: Boolean = false,
    /** Consecutive automatic attempts whose install confirmation didn't go through. */
    val confirmFailures: Int = 0,
    /** Wall-clock time of the next confirmation retry, when one is scheduled. */
    val nextRetryAtMs: Long? = null,
    /** What is being downloaded or installed; with a wait set it can be older than [available]. */
    val installing: OtaManifest? = null,
    /** The set wait and what it applies to; null without one. */
    val releaseWait: OtaReleaseWaitState? = null,
    /** How much of [installing] is here while it downloads; null before the first percent. Only for this screen. */
    val downloadPercent: Int? = null,
    /** What the running version brought, in its release's own words, in its first days ([OtaWhatsNew]). */
    val whatsNew: String? = null,
) {
  val busy: Boolean
    get() = phase == OtaPhase.CHECKING || phase == OtaPhase.DOWNLOADING || phase == OtaPhase.INSTALLING
}

internal enum class OtaAction(val wire: String) { CHECK("check"), INSTALL("install") }

internal data class OtaRequest(val action: OtaAction, val force: Boolean)

/**
 * Wire format shared by fleet `/update/ota` and paired-phone `/remote/ota`:
 * state `{installed:{versionCode,versionName}, status, available:{versionCode,versionName,notes,size}|null,
 * lastCheckAt|null, error:{code,message}|null, waitingFor|null, devMode, wait:{days,next:{versionCode,versionName}|null,
 * leftMs}|null}` (`wait` is null without a set wait; `leftMs` counts time switched on); POST `{action: check|install, force?}`.
 */
internal object OtaWire {
  fun decode(body: JSONObject): OtaRequest? {
    val action = OtaAction.values().firstOrNull { it.wire == body.optString("action") } ?: return null
    return OtaRequest(action, body.optBoolean("force", false))
  }

  fun toJson(s: OtaState): JSONObject = JSONObject()
      .put("installed", JSONObject().put("versionCode", s.installedVersionCode).put("versionName", s.installedVersionName))
      .put("status", s.phase.wire)
      .put("available", s.available?.let(::available) ?: JSONObject.NULL)
      .put("lastCheckAt", s.lastCheckAtMs ?: JSONObject.NULL)
      .put("error", s.error?.let { JSONObject().put("code", it.code).put("message", it.message) } ?: JSONObject.NULL)
      .put("waitingFor", s.waitingFor?.wire ?: JSONObject.NULL)
      .put("devMode", s.devMode)
      .put("retry", if (s.confirmFailures > 0) JSONObject().put("failures", s.confirmFailures)
          .put("nextAt", s.nextRetryAtMs ?: JSONObject.NULL) else JSONObject.NULL)
      .put("wait", s.releaseWait?.let(::wait) ?: JSONObject.NULL)

  private fun wait(w: OtaReleaseWaitState): JSONObject = JSONObject()
      .put("days", w.days)
      .put("next", w.next?.let { JSONObject().put("versionCode", it.versionCode).put("versionName", it.versionName) }
          ?: JSONObject.NULL)
      .put("leftMs", w.leftMs)

  private fun available(m: OtaManifest): JSONObject = JSONObject()
      .put("versionCode", m.versionCode)
      .put("versionName", m.versionName)
      .put("notes", m.notes)
      .put("size", m.size)
}

internal data class OtaRowCopy(val title: String, val subtitle: String, val action: String, val enabled: Boolean)

/** Settings row copy: "Hearthpane 1.228" · "Up to date · Checked 3:12 PM" · "Check for updates". */
internal object OtaCopy {
  const val CHECK = "Check for updates"
  const val UPDATE_NOW = "Update now"
  private const val SEPARATOR = " · "

  fun row(s: OtaState, checkedLabel: String?): OtaRowCopy {
    val title = listOf(Brand.NAME, s.installedVersionName).filter { it.isNotBlank() }.joinToString(" ")
    if (s.devMode) return OtaRowCopy(title, OtaError.DEV_MODE.message, CHECK, enabled = false)
    val next = s.available?.let { "${Brand.NAME} ${it.versionName}" } ?: Brand.NAME
    val working = s.installing?.let { "${Brand.NAME} ${it.versionName}" } ?: next
    val checked = checkedLabel?.let { "Checked $it" }
    val subtitle = when (s.phase) {
      OtaPhase.IDLE -> "Not checked yet"
      OtaPhase.CHECKING -> "Checking for updates…"
      OtaPhase.UP_TO_DATE -> join("Up to date", checked)
      OtaPhase.AVAILABLE -> join("$next available", waitNote(s), s.available?.notes)
      OtaPhase.DOWNLOADING -> s.downloadPercent?.let { "Downloading $working, $it%" } ?: "Downloading $working…"
      OtaPhase.INSTALLING -> "Installing $working. ${Brand.NAME} restarts when it's done."
      OtaPhase.FAILED -> join(s.error?.message ?: OtaError.INSTALL.message, checked)
    }
    val action = if (s.available != null && s.phase != OtaPhase.UP_TO_DATE) UPDATE_NOW else CHECK
    return OtaRowCopy(title, subtitle, action, enabled = !s.busy)
  }

  /** The line under the row. Not while a newer version is known: then the row tells what that one brings. */
  fun whatsNew(s: OtaState): String? =
      s.whatsNew?.takeIf { it.isNotBlank() && s.available == null }?.let { "New in this version: $it" }

  private fun waitNote(s: OtaState): String? {
    val days = s.releaseWait?.takeIf { it.holding }?.days ?: return null
    return "Waits ${if (days == 1) "1 day" else "$days days"} before it installs by itself"
  }

  private fun join(vararg parts: String?): String = parts.filterNot { it.isNullOrBlank() }.joinToString(SEPARATOR)
}
