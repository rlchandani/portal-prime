/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the Alerts screen lists as resolved: the last [CcAlertRules.RESOLVED_MAX], also of the time nobody had it open.
 * The engine reports to it after every live publish. An alert that is missing is not over yet: its sensor must be
 * there and say so ([over]). Engine thread, except [resolved].
 */
internal class CcAlertHistory {
  private val state = MutableStateFlow<List<CcResolvedAlert>>(emptyList())
  /** Seen active and not over yet, as last shown. */
  private var open: Map<String, CcAlertItem> = emptyMap()
  val resolved: StateFlow<List<CcResolvedAlert>> get() = state

  /** What an earlier process kept, below what this one has already found. */
  fun restore(kept: List<CcResolvedAlert>) {
    val known = state.value.mapTo(HashSet()) { it.alert.id }
    state.value = (state.value + kept.filter { it.alert.id !in known }).take(CcAlertRules.RESOLVED_MAX)
  }

  /**
   * The [active] alerts of a live snapshot. [entityOf]: the sensor as Home Assistant has it, null when it isn't
   * watched now or not confirmed. [done]: appliances that have finished ([CcLive.done]).
   */
  fun observe(active: List<CcAlertItem>, now: Long, done: Map<String, Long>, entityOf: (String) -> CcEntity?) {
    val current = active.associateBy { it.alert.id }
    val missing = open.values.filter { it.alert.id !in current && !continued(it.alert, active) }
    val ended = missing.filter { item -> entityOf(item.alert.entityId)?.let { over(item.alert, it, now, done) } == true }
    val endedIds = ended.mapTo(HashSet()) { it.alert.id }
    open = missing.filter { it.alert.id !in endedIds }.associateBy { it.alert.id } + current
    // Two sensors of one door: only the last one that closes makes the row.
    ended.filter { gone -> active.none { it.alert.kind == gone.alert.kind && it.alert.title == gone.alert.title } }
        .distinctBy { it.alert.kind to it.alert.title }.forEach { add(it.alert, it.icon, entityOf(it.alert.entityId)?.let(CcKind::of), now) }
  }

  /** Somebody dismissed it here; once it is over in the house, its row moves up. */
  fun dismissed(alert: CcAlert, icon: String, sensor: CcKind?, now: Long) = add(alert, icon, sensor, now)

  /** One row for each alert: a battery that is low again some months later has the same id. */
  private fun add(alert: CcAlert, icon: String, sensor: CcKind?, now: Long) {
    val others = state.value.filter { it.alert.id != alert.id }
    state.value = (listOf(CcResolvedAlert(alert, now, icon, sensor)) + others).take(CcAlertRules.RESOLVED_MAX)
  }

  /** The same sensor's alert under a new id: Home Assistant was restarted and counts from then on. */
  private fun continued(alert: CcAlert, active: List<CcAlertItem>): Boolean =
      active.any { it.alert.entityId == alert.entityId && it.alert.kind == alert.kind }

  /** Whether the house says that [alert] has ended: not when it was only dismissed, hidden or not yet due again. */
  private fun over(alert: CcAlert, entity: CcEntity, now: Long, done: Map<String, Long>): Boolean {
    if (entity.unavailable) return false
    // A door that is open doesn't report its low battery meanwhile.
    val asked = if (alert.kind == CcKind.BATTERY && CcKind.of(entity) != CcKind.BATTERY) entity.copy(state = "off") else entity
    return CcAlerts.active(mapOf(entity.id to asked), maxOf(now, entity.lastChanged), warnAfterMin = 0,
        appliancesDone = done.filterKeys { it == entity.id }).none { it.kind == alert.kind }
  }
}

// --- engine side (engine thread) ----------------------------------------------------------

/** Changes are written together, this long after the first of them. */
internal const val ALERT_HISTORY_SAVE_MS = 30_000L

internal fun CcEngine.loadAlertHistory() {
  if (historyLoaded) return
  historyLoaded = true
  history.restore(host.loadAlertHistory())
  historySaved = history.resolved.value
}

/** Only while live. A dry run's made-up states are not the house. */
internal fun CcEngine.observeAlertHistory() {
  if (dryRun) return
  history.observe(ui.alertCards.active, clock(), live.done) { id -> live.raw[id]?.takeIf { id !in unconfirmed } }
  saveAlertHistorySoon()
}

internal fun CcEngine.dismissedInHistory(alert: CcAlert) {
  if (dryRun) return
  val sensor = ui.entities[alert.entityId]
  history.dismissed(alert, CcAlertRules.icon(alert, sensor), sensor?.let(CcKind::of), clock())
  saveAlertHistorySoon()
}

private fun CcEngine.saveAlertHistorySoon() {
  if (history.resolved.value === historySaved || historySave?.isDone == false) return
  historySave = sched.schedule(ALERT_HISTORY_SAVE_MS) {
    post {
      historySave = null
      val rows = history.resolved.value
      historySaved = rows // also when the disk is full: the next change tries again
      host.saveAlertHistory(rows)
    }
  }
}

// --- the file -----------------------------------------------------------------------------

/** The file's form (pure). A row that can't be read is left out; anything else damaged gives none. */
internal object CcAlertHistoryJson {
  private const val VERSION = 1

  fun encode(rows: List<CcResolvedAlert>): String = JSONObject().put("v", VERSION)
      .put("rows", JSONArray().also { list -> rows.forEach { list.put(row(it)) } }).toString()

  fun decode(text: String): List<CcResolvedAlert> = runCatching {
    val root = JSONObject(text)
    val rows = if (root.optInt("v") == VERSION) root.optJSONArray("rows") else null
    (0 until (rows?.length() ?: 0)).mapNotNull { at -> runCatching { alert(rows!!.getJSONObject(at)) }.getOrNull() }
        .distinctBy { it.alert.id }.take(CcAlertRules.RESOLVED_MAX)
  }.getOrDefault(emptyList())

  private fun row(r: CcResolvedAlert): JSONObject = JSONObject().put("at", r.at).put("id", r.alert.id)
      .put("severity", r.alert.severity.name).put("kind", r.alert.kind.name).put("entity", r.alert.entityId)
      .put("title", r.alert.title).put("body", r.alert.body).put("since", r.alert.since).put("action", r.alert.action.name)
      .also { o -> r.alert.deviceClass?.let { o.put("cls", it) }; r.icon?.let { o.put("icon", it) }; r.sensor?.let { o.put("sensor", it.name) } }

  private fun alert(o: JSONObject): CcResolvedAlert = CcResolvedAlert(
      CcAlert(o.getString("id"), CcSeverity.valueOf(o.getString("severity")), CcKind.valueOf(o.getString("kind")), o.getString("entity"),
          o.getString("title"), o.getString("body"), o.getLong("since"), CcAlertAction.valueOf(o.getString("action")), text(o, "cls")),
      o.getLong("at"), text(o, "icon"), runCatching { text(o, "sensor")?.let(CcKind::valueOf) }.getOrNull())

  private fun text(o: JSONObject, key: String): String? = if (o.has(key)) o.getString(key) else null
}

/**
 * The resolved alerts on this Portal's disk. They tell when a door was open, so they are in `no_backup`: neither
 * Android's backup nor ours has them. Engine thread only.
 */
internal object CcAlertHistoryStore {
  private const val FILE = "control_center_alert_history.json"

  // noBackupFilesDir is null only on a JVM test mock; File(null, name) would write to the working directory.
  private fun file(context: Context): File? = context.noBackupFilesDir?.let { File(it, FILE) }

  fun load(context: Context): List<CcResolvedAlert> = runCatching {
    file(context)?.takeIf { it.exists() }?.readText()?.let(CcAlertHistoryJson::decode).orEmpty()
  }.onFailure { Log.w(CcEngine.TAG, "alert history unreadable (${it.javaClass.simpleName})") }.getOrDefault(emptyList())

  fun save(context: Context, rows: List<CcResolvedAlert>): Boolean = runCatching {
    val file = file(context) ?: return false
    val tmp = File(file.path + ".tmp")
    tmp.writeText(CcAlertHistoryJson.encode(rows))
    check(tmp.renameTo(file)) { "rename failed" }
  }.onFailure { Log.w(CcEngine.TAG, "alert history not saved (${it.javaClass.simpleName})") }.isSuccess
}
