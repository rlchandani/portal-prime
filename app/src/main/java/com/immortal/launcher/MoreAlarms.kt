/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Portal's alarms beyond the main one ([AlarmConfig], id [MAIN_ID], the one Tools › Alarm edits). Jarvis adds
 * them ("also wake me at 6:30 on Saturdays"); each is armed by [AlarmScheduler] with its own request code and rings
 * through [AlarmReceiver] like the main alarm. Up to [MAX] are kept, ids 1..[MAX]. The codec is pure and tolerant:
 * a bad entry is dropped, never the whole list.
 */
internal object MoreAlarms {
  const val MAIN_ID = 0
  const val MAX = 5
  internal const val PREFS = "immortal_alarms_more"
  internal const val KEY = "alarms"
  private const val TAG = "ImmortalAlarm"
  private val lock = Any()

  /** One alarm with its slot id ([MAIN_ID] for the main alarm). */
  data class Alarm(val id: Int, val config: AlarmConfig.Config)

  fun encode(alarms: List<Alarm>): String = JSONArray().apply {
    alarms.forEach { a ->
      val c = a.config
      put(JSONObject().put("id", a.id).put("enabled", c.enabled).put("hour", c.hour).put("minute", c.minute)
          .put("label", c.label).put("days", JSONArray(c.days.sorted())))
    }
  }.toString()

  fun decode(raw: String?): List<Alarm> {
    val array = runCatching { JSONArray(raw ?: return emptyList()) }.getOrNull() ?: return emptyList()
    val out = LinkedHashMap<Int, Alarm>()
    for (i in 0 until array.length()) {
      val o = array.optJSONObject(i) ?: continue
      val alarm = runCatching { entry(o) }.getOrNull() ?: continue
      if (alarm.id !in out) out[alarm.id] = alarm
    }
    return out.values.sortedBy { it.id }
  }

  private fun entry(o: JSONObject): Alarm? {
    val id = o.optInt("id", -1).takeIf { it in 1..MAX } ?: return null
    val hour = o.optInt("hour", -1).takeIf { it in 0..23 } ?: return null
    val minute = o.optInt("minute", -1).takeIf { it in 0..59 } ?: return null
    val daysJson = o.optJSONArray("days") ?: JSONArray()
    val days = (0 until daysJson.length()).map { daysJson.optInt(it, -1) }.filter { it in 1..7 }.toSet()
    val label = o.optString("label").trim().ifEmpty { "Alarm" }
    return Alarm(id, AlarmConfig.Config(o.optBoolean("enabled", false), hour, minute, label, days))
  }

  /** The lowest free id, or null when [MAX] are kept. */
  fun freeId(alarms: List<Alarm>): Int? = (1..MAX).firstOrNull { id -> alarms.none { it.id == id } }

  /**
   * [alarms] with a new, turned-on alarm in the lowest free slot (Tools › Alarm's Add alarm); null when all [MAX] are
   * kept. Never takes a turned-off alarm's slot: the household may want it back.
   */
  fun add(alarms: List<Alarm>, config: AlarmConfig.Config): List<Alarm>? {
    val id = freeId(alarms) ?: return null
    return put(alarms, Alarm(id, config.copy(enabled = true, label = config.label.trim().ifEmpty { "Alarm" })))
  }

  /** What came of Tools › Alarm's Change ([changed]). */
  sealed interface Change {
    data class Saved(val alarms: List<Alarm>) : Change
    data object Gone : Change
    /** Jarvis moved it, or gave a turned-off alarm's slot to another one, which must keep ringing. */
    data object Different : Change
  }

  /**
   * [alarms] with alarm [id] set to [config], keeping its id, unless it is no longer the alarm that was [opened]. On
   * when it was on at opening (a one-time alarm may have rung since) or is on now. Saving the same change twice is fine.
   */
  fun changed(alarms: List<Alarm>, id: Int, config: AlarmConfig.Config, opened: AlarmConfig.Config): Change {
    val saved = alarms.firstOrNull { it.id == id }?.config ?: return Change.Gone
    val same = saved == opened.copy(enabled = saved.enabled) || saved == config.copy(enabled = saved.enabled)
    if (!same) return Change.Different
    return Change.Saved(put(alarms, Alarm(id, config.copy(enabled = opened.enabled || saved.enabled))))
  }

  /** [alarms] with [alarm] put in its slot (added or replaced). */
  fun put(alarms: List<Alarm>, alarm: Alarm): List<Alarm> =
      (alarms.filterNot { it.id == alarm.id } + alarm).sortedBy { it.id }

  /** The saved alarms; one the ledger keeps off ([AlarmLedger.keptOff]) is off, whatever is saved. */
  fun load(context: Context): List<Alarm> {
    val saved = decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))
    if (saved.none { it.config.enabled }) return saved
    val off = AlarmLedgerStore.keptOff(context)
    return if (off.isEmpty()) saved else saved.map { if (it.id in off) it.copy(config = it.config.copy(enabled = false)) else it }
  }

  /** [load] for a screen: a list that can't be opened shows as empty instead of closing the app. Never arm or save from it. */
  internal fun loadForScreen(context: Context): List<Alarm> = runCatching { load(context) }
      .onFailure { Log.w(TAG, "the other alarms can't be shown", it) }.getOrDefault(emptyList())

  /** [load] once no [edit] is under way, so a list the disk is about to refuse is never armed. */
  internal fun loadSettled(context: Context): List<Alarm> = synchronized(lock) { load(context) }

  /**
   * Whether the saved list can't be told: reading fails, or there is no list. Android gives an empty file for a damaged
   * one, and removing the last alarm saves an empty list. Also true before the first alarm is saved.
   */
  internal fun unreadable(context: Context): Boolean = runCatching {
    val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
    if (raw != null) JSONArray(raw)
    raw == null
  }.getOrDefault(true)

  /** [unreadable], and saving a list over it could lose the alarms in it. */
  internal fun wouldLose(context: Context): Boolean = runCatching {
    val empty = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) == null
    unreadable(context) && alarmsAtStake(context, PREFS, 1..MAX, readsEmpty = empty)
  }.getOrDefault(true)

  /**
   * Saves [alarms] in place of a damaged list. False, and nothing written, when there is a list, an empty one included
   * (that counts), or without [AlarmRepairProof]. Settings that can't be opened throw; a disk that refuses leaves them
   * as they were, with an [AlarmNotSavedException].
   */
  internal fun repair(context: Context, alarms: List<Alarm>): Boolean = synchronized(lock) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY, null)
    val list = raw?.let { runCatching { JSONArray(it) }.getOrNull() }
    val damaged = list == null && AlarmRepairProof.holds(context, PREFS, 1..MAX, textDamaged = raw != null)
    if (damaged) write(context, alarms.sortedBy { it.id })
    damaged
  }

  fun find(context: Context, id: Int): Alarm? = load(context).firstOrNull { it.id == id }

  /**
   * Applies [change] to the saved list under a lock; returns it. Refused by the disk: unchanged, [AlarmNotSavedException].
   * A list that can't be read is not replaced ([AlarmsUnreadableException]) unless [always]: every alarm is to go off.
   */
  fun edit(context: Context, always: Boolean = false, change: (List<Alarm>) -> List<Alarm>): List<Alarm> = synchronized(lock) {
    if (!always && wouldLose(context)) throw AlarmsUnreadableException()
    val next = change(load(context))
    write(context, next)
    next
  }

  /**
   * Under [lock]. The alarms that are on count again first ([AlarmLedgerStore.turnOn]), or a new one in the slot of one
   * that was kept off would stay silent. If anything is refused, those are kept off as before.
   */
  private fun write(context: Context, alarms: List<Alarm>) {
    val turnedOn = mutableListOf<Int>()
    try {
      alarms.filter { it.config.enabled }.forEach { if (AlarmLedgerStore.turnOn(context, it.id)) turnedOn += it.id }
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).saveAlarm { putString(KEY, encode(alarms)) }
    } catch (e: AlarmNotSavedException) {
      if (turnedOn.isNotEmpty()) AlarmLedgerStore.edit(context) { turnedOn.fold(it) { l, id -> l.turnedOff(id) } }
      throw e
    }
  }

  /** The main alarm then the others, as one list. */
  fun all(context: Context): List<Alarm> = listOf(Alarm(MAIN_ID, AlarmConfig.load(context))) + load(context)

  /** Observes the others' saved list; disposal unregisters the listener. A list that can't be opened is not observed. */
  fun observe(context: Context, changed: () -> Unit): () -> Unit {
    val store = runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
        .onFailure { Log.w(TAG, "the other alarms can't be observed", it) }.getOrNull() ?: return {}
    return observeSettingsPreferenceChanges(store, setOf(KEY), changed)
  }
}
