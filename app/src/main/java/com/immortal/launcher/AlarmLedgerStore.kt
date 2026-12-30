/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.immortal.launcher.jarvis.wake.WakeHereCopy
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Saves the [AlarmLedger] at once (a power cut can follow) and shares it with the screens that show alarms. */
internal object AlarmLedgerStore {
  internal const val PREFS = "immortal_alarm_ledger"
  private const val KEY = "ledger"
  private const val TAG = "ImmortalAlarm"
  private val lock = Any()
  private val state = MutableStateFlow<AlarmLedger?>(null)

  /** The settings first read by this process, and when their file was last written before that. */
  private var firstRead: Pair<SharedPreferences, Long>? = null

  /** Alarm settings saved last after that, but before this process: the ledger never heard of it. By name, with their time. */
  private var unheard: Map<String, Long> = emptyMap()

  /** The ledger's settings while the disk has refused their newest values: only this process knows those. */
  private var behind: SharedPreferences? = null

  /** Null until the first [load]. */
  val ledger: StateFlow<AlarmLedger?> = state.asStateFlow()

  fun now(context: Context): AlarmLedger.Moment = AlarmLedger.Moment(System.currentTimeMillis(), SystemClock.elapsedRealtime(),
      runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0) }.getOrDefault(0))

  fun load(context: Context): AlarmLedger = synchronized(lock) {
    val prefs = prefs(context)
    val raw = prefs.getString(KEY, null)
    // Once read: Android has then put back its older copy if a write was cut off, and nothing is written before a read.
    if (firstRead?.first !== prefs) {
      val written = fileTime(context)
      firstRead = prefs to written
      unheard = if (raw == null) emptyMap() else listOf(AlarmConfig.PREFS, MoreAlarms.PREFS)
          .associateWith { settingsTime(context, it) }.filterValues { it > written }
    }
    AlarmLedgerCodec.decode(raw).also { state.value = it }
  }

  /** When the ledger this process started with was written; 0 when that can't be told. Later writes don't count. */
  fun writtenBeforeThisStart(context: Context): Long = synchronized(lock) {
    load(context)
    firstRead?.second ?: 0L
  }

  /**
   * Whether alarm settings [name] are still as they were saved after the ledger this process started with, so what it
   * says of them may be old. A save by this process ends that: the ledger hears of it.
   */
  fun mayBeBehind(context: Context, name: String): Boolean = synchronized(lock) {
    load(context)
    unheard[name]?.let { it == settingsTime(context, name) } ?: false
  }

  private fun settingsTime(context: Context, name: String): Long =
      runCatching { WakeHereCopy.prefsFile(context, name)?.lastModified() }.getOrNull() ?: 0L

  private fun fileTime(context: Context): Long = runCatching {
    WakeHereCopy.prefsFile(context, PREFS)?.takeUnless { File(it.path + ".bak").exists() }?.lastModified()
  }.getOrNull() ?: 0L

  fun edit(context: Context, change: (AlarmLedger) -> AlarmLedger): AlarmLedger = write(context, change).first

  /** As [edit]; false when the disk refused it, so a restart forgets the change. */
  fun saved(context: Context, change: (AlarmLedger) -> AlarmLedger): Boolean = write(context, change).second

  /** [id] is off only until a restart: the disk refused to remember it. */
  fun offUntilRestart(context: Context, id: Int): Boolean =
      synchronized(lock) { behind === prefs(context) && keptOff(context, id) }

  /** See [AlarmLedger.keptOff]. A ledger that can't be read says nothing: in doubt it rings. */
  fun keptOff(context: Context, id: Int): Boolean = id in keptOff(context)

  fun keptOff(context: Context): Set<Int> = runCatching { load(context).keptOff }.getOrDefault(emptySet())

  /**
   * [id] is being turned on, so its own settings count again; before those are written, so that in doubt it rings. Refused
   * by the disk, a restart would silence it: it stays off, with an [AlarmNotSavedException]. True when it was [keptOff].
   */
  fun turnOn(context: Context, id: Int): Boolean = synchronized(lock) {
    if (!keptOff(context, id)) return@synchronized false
    if (!saved(context) { it.turnedOn(id) }) {
      edit(context) { it.turnedOff(id) }
      throw AlarmNotSavedException()
    }
    true
  }

  private fun write(context: Context, change: (AlarmLedger) -> AlarmLedger): Pair<AlarmLedger, Boolean> = synchronized(lock) {
    val prefs = prefs(context)
    val before = load(context)
    val next = change(before)
    val saved = (next == before && behind !== prefs) || prefs.edit().putString(KEY, AlarmLedgerCodec.encode(next)).commit()
    behind = if (saved) null else prefs
    if (!saved) Log.w(TAG, "alarm ledger not saved")
    state.value = next
    next to saved
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Tolerant: a damaged entry is dropped, never the whole ledger. */
internal object AlarmLedgerCodec {
  fun encode(l: AlarmLedger): String = JSONObject()
      .put("armed", array(l.armed.values) { JSONObject().put("id", it.id).put("label", it.label).put("at", it.atMs)
          .put("spec", it.spec).put("setAt", it.setAtMs).apply { if (it.doubted) put("doubted", true) } })
      .put("snoozes", array(l.snoozes.values) { JSONObject().put("id", it.id).put("label", it.label)
          .put("minutes", it.minutes).put("at", it.atMs).put("elapsedAt", it.elapsedAtMs)
          .put("elapsedSet", it.elapsedSetMs).put("boot", it.boot).put("unsure", it.clockUnsure) })
      .apply { l.ringing?.let { put("ringing", JSONObject().put("id", it.id).put("label", it.label).put("since", it.sinceMs)
          .put("earlier", array(it.earlier, ::missed))) } }
      .put("missed", array(l.missed, ::missed))
      .apply { if (l.keptOff.isNotEmpty()) put("off", JSONArray(l.keptOff.sorted())) }
      .apply { l.lightWaiting?.let { put("lightWaiting", missed(it)) } }
      .toString()

  fun decode(raw: String?): AlarmLedger {
    val o = runCatching { JSONObject(raw ?: return AlarmLedger()) }.getOrNull() ?: return AlarmLedger()
    return AlarmLedger(
        armed = items(o.optJSONArray("armed")) { AlarmLedger.Armed(it.getInt("id"), it.getString("label"),
            it.getLong("at"), it.getString("spec"), it.getLong("setAt"), it.optBoolean("doubted")) }.associateBy { it.id },
        snoozes = items(o.optJSONArray("snoozes")) { AlarmLedger.Snooze(it.getInt("id"), it.getString("label"),
            it.getInt("minutes"), it.getLong("at"), it.getLong("elapsedAt"), it.getLong("elapsedSet"),
            it.getInt("boot"), it.optBoolean("unsure")) }.associateBy { it.id },
        ringing = o.optJSONObject("ringing")?.let { runCatching {
          AlarmLedger.Ringing(it.getInt("id"), it.getString("label"), it.getLong("since"),
              items(it.optJSONArray("earlier"), ::missed)) }.getOrNull() },
        missed = items(o.optJSONArray("missed"), ::missed),
        keptOff = o.optJSONArray("off")?.let { ids -> (0 until ids.length()).mapNotNull { ids.opt(it) as? Int }.toSet() }
            .orEmpty(),
        lightWaiting = o.optJSONObject("lightWaiting")?.let { runCatching { missed(it) }.getOrNull() })
  }

  private fun missed(m: AlarmLedger.Missed) = JSONObject().put("id", m.id).put("label", m.label).put("at", m.atMs)
  private fun missed(o: JSONObject) = AlarmLedger.Missed(o.getInt("id"), o.getString("label"), o.getLong("at"))

  private fun <T> array(items: Collection<T>, json: (T) -> JSONObject) = JSONArray().apply { items.forEach { put(json(it)) } }

  private fun <T> items(a: JSONArray?, read: (JSONObject) -> T): List<T> =
      (0 until (a?.length() ?: 0)).mapNotNull { i -> a?.optJSONObject(i)?.let { runCatching { read(it) }.getOrNull() } }
}
