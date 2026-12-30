/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.Calendar
import org.json.JSONArray
import org.json.JSONObject
import com.immortal.launcher.settings.SettingsRegistry

internal object RemoteScenes {
  private const val TAG = "RemoteScenes"
  /** The planned time in a scene's alarm; missing in one armed by an older version. */
  internal const val EXTRA_PLANNED = "planned"
  /** The same moment by the clock that runs since the start of the Portal and that nobody can set. */
  internal const val EXTRA_PLANNED_REAL = "planned_real"
  /** This late a scene always runs. */
  internal const val LATE_MS = 10 * 60_000L
  /** The alarm is inexact: when Android itself took this long to bring it, the scene still runs. */
  internal const val HELD_BACK_MS = 60 * 60_000L

  fun validate(scenes: JSONArray): RemoteCompanionValidation = RemoteScenePolicy.validate(scenes) { id, values ->
    SettingsRegistry.domain(id)?.let { RemoteSnapshotPolicy.validateValues(it, values) } == true
  }

  fun start(c: Context, scene: JSONObject, scheduled: Boolean = false): JSONObject? {
    val copy = JSONObject(scene.toString())
    val ops = RemoteCompanionOperations.get(c)
    val target = JSONObject().put("id", copy.getString("id"))
    val operation = ops.start("scene", target) {
      val results = JSONArray()
      val steps = copy.getJSONArray("steps")
      // Revalidate at execution time as stored sources/apps can have changed since saving.
      if (!validate(JSONArray().put(copy)).valid) return@start JSONArray().put(RemoteCompanionOperations.result(false, "invalid_scene"))
      for (i in 0 until steps.length()) {
        val step = steps.getJSONObject(i)
        val result = runCatching {
          when (step.getString("type")) {
            "wait" -> { Thread.sleep(step.getLong("ms")); RemoteCompanionOperations.result(true, "waited") }
            "settings" -> synchronized(RemoteCompanionStore.mutationLock) {
              val domain = SettingsRegistry.domain(step.getString("domain"))
              val values = step.getJSONObject("values")
              if (domain == null || !RemoteSnapshotPolicy.validateValues(domain, values)) RemoteCompanionOperations.result(false, "invalid_settings")
              else {
                RemoteSnapshotPolicy.applyVerified(c, domain, values).put("result", "settings")
              }
            }
            "source" -> source(c, step.getJSONObject("values"))
            "launch" -> ops.action(JSONObject().put("action", "launch").put("packageName", step.getString("packageName")))
            else -> ops.action(step)
          }
        }.getOrElse { RemoteCompanionOperations.result(false, "step_failed") }
        results.put(result.put("step", i).put("type", step.getString("type")))
        if (!result.getBoolean("ok")) break
      }
      results
    }
    if (operation == null && scheduled) ops.history.recordFailure("scene", target, "busy", "scheduled")
    return operation
  }

  private fun source(c: Context, step: JSONObject): JSONObject = synchronized(RemoteCompanionStore.mutationLock) {
    val s = ScreensaverConfig.load(c)
    val body = JSONObject()
    when (step.optString("source").ifBlank { "folder" }) {
      "default" -> body.put("source", "default")
      "local", "folder" -> {
        val folder = step.getString("folderPath")
        if (!RemoteCompanionPhotos.allowedFolder(folder) || !File(folder).isDirectory) return@synchronized RemoteCompanionOperations.result(false, "folder_unavailable")
        body.put("folderPath", folder)
      }
      "immich" -> { if (s.immichUrl.isNullOrBlank() || s.immichKey.isNullOrBlank()) return@synchronized RemoteCompanionOperations.result(false, "source_not_configured"); body.put("immichUrl", s.immichUrl).put("immichKey", s.immichKey) }
      "smb" -> { if (s.smbHost.isNullOrBlank() || s.smbShare.isNullOrBlank()) return@synchronized RemoteCompanionOperations.result(false, "source_not_configured"); body.put("smbHost", s.smbHost).put("smbShare", s.smbShare).put("smbPath", s.smbPath ?: "").put("smbUser", s.smbUser ?: "").put("smbPass", s.smbPass ?: "") }
      "dav" -> { if (s.davUrl.isNullOrBlank()) return@synchronized RemoteCompanionOperations.result(false, "source_not_configured"); body.put("davUrl", s.davUrl).put("davUser", s.davUser ?: "").put("davPass", s.davPass ?: "") }
      "web" -> { if (s.webUrl.isNullOrBlank()) return@synchronized RemoteCompanionOperations.result(false, "source_not_configured"); body.put("webUrl", s.webUrl) }
      "album" -> { if (s.albumUrl.isNullOrBlank()) return@synchronized RemoteCompanionOperations.result(false, "source_not_configured"); body.put("albumUrl", s.albumUrl) }
    }
    val applied = FleetScreensaver.apply(c, body)
    SettingsGuard.afterScreensaverApply(c, applied)
    RemoteCompanionOperations.result(applied.isNotEmpty(), "source").put("source", step.optString("source").ifBlank { "folder" })
  }

  private fun pending(c: Context, id: String, plannedMs: Long = 0L, plannedRealMs: Long = 0L): PendingIntent = PendingIntent.getBroadcast(c, 0,
      Intent(c, RemoteSceneReceiver::class.java).setAction("com.immortal.launcher.REMOTE_SCENE").setData(android.net.Uri.parse("immortal-scene://$id")).putExtra("id", id).putExtra(EXTRA_PLANNED, plannedMs).putExtra(EXTRA_PLANNED_REAL, plannedRealMs),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

  fun replace(c: Context, scenes: JSONArray, now: Long = System.currentTimeMillis()) = synchronized(RemoteCompanionStore.mutationLock) {
    val old = RemoteCompanionStore.scenes(c)
    val alarm = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    // A damaged scene without an id has no alarm, and must not stop the list from being saved anew.
    for (i in 0 until old.length()) old.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }?.let { alarm.cancel(pending(c, it)) }
    RemoteCompanionStore.update(c, "scenes", withoutLeftOut(scenes))
    val before = fingerprints(old)
    val after = fingerprints(scenes)
    SceneAlarmNotes.forNewList(c, after.keys, unchanged = after.keys.filter { after[it] == before[it] }.toSet())
    rearm(c, now)
  }
  /** What each scene says, by its id, however its fields are ordered. Of two with one id the first counts. */
  private fun fingerprints(scenes: JSONArray): Map<String, String> = withoutLeftOut(scenes).let { saved ->
    (0 until saved.length()).mapNotNull { saved.optJSONObject(it) }.distinctBy { it.optString("id") }
        .associate { it.optString("id") to RemoteSnapshotPolicy.revision(it, JSONObject()) }
  }
  /** Scenes as they are saved: their settings steps without what a scene may not carry ([RemoteSnapshotPolicy]). */
  internal fun withoutLeftOut(scenes: JSONArray): JSONArray = JSONArray(scenes.toString()).also { copy ->
    for (i in 0 until copy.length()) {
      val steps = copy.optJSONObject(i)?.optJSONArray("steps") ?: continue
      for (k in 0 until steps.length()) {
        val step = steps.optJSONObject(k)?.takeIf { it.optString("type") == "settings" } ?: continue
        step.optJSONObject("values")?.let { step.put("values", RemoteSnapshotPolicy.withoutLeftOut(step.optString("domain"), it)) }
      }
    }
  }
  /**
   * Arms every scene: after a start of the Portal, an update, or any change of the clock. One that is due but that
   * Android still holds back keeps its time and so comes at once, instead of moving to its next day.
   */
  fun rearm(c: Context, now: Long = System.currentTimeMillis()) {
    val scenes = RemoteCompanionStore.scenes(c)
    val ids = mutableSetOf<String>()
    var damaged = 0
    // Each scene alone: a damaged one keeps none of the others from running. Of two with one id the first counts.
    for (i in 0 until scenes.length()) {
      val scene = scenes.optJSONObject(i)
      if (scene == null || !ids.add(scene.optString("id")) || !validate(JSONArray().put(scene)).valid) { damaged++; continue }
      arm(c, scene, now, held(c, scene, now))
    }
    if (damaged > 0) Log.w(TAG, "$damaged of ${scenes.length()} saved scenes are damaged and were not armed")
  }

  /**
   * The run [scene] was armed for in this start of the Portal, when it is due and still in time but has not arrived. In
   * another time zone it may no longer be at the scene's own time of day: then that time counts, not the old moment.
   */
  private fun held(c: Context, scene: JSONObject, now: Long): ScenePlan? {
    val schedule = scene.optJSONObject("schedule") ?: return null
    return SceneAlarmNotes.armed(c, scene.getString("id"))?.takeIf {
      it.boot != SceneAlarmNotes.UNKNOWN_BOOT && it.boot == SceneAlarmNotes.boot(c) &&
          inTime(now - it.atMs, SystemClock.elapsedRealtime() - it.realMs) && nextTime(schedule, it.atMs - 1L) == it.atMs
    }
  }

  /** Arms [held], or else the next time of [scene], a valid one, if it has a schedule that is on. */
  private fun arm(c: Context, scene: JSONObject, now: Long, held: ScenePlan? = null) {
    val schedule = scene.optJSONObject("schedule")?.takeIf { it.optBoolean("enabled") } ?: return
    val id = scene.getString("id")
    val plan = held ?: nextTime(schedule, now).let { ScenePlan(it, SystemClock.elapsedRealtime() + (it - now), SceneAlarmNotes.boot(c)) }
    (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, plan.atMs,
        pending(c, id, plan.atMs, plan.realMs))
    SceneAlarmNotes.noteArmed(c, id, plan)
  }

  /**
   * The alarm of scene [id], planned for [plannedMs] (null: not known), arrived: arms its next one, and runs the scene
   * unless that time is long past ([inTime]). An alarm ahead of its time means the clock was set back: the one just
   * armed runs it. A run that was had already is not had again: its alarm can come twice when it was armed anew while the
   * first was on its way. The other scenes keep their alarms: one that Android still holds back would move to its next day.
   */
  internal fun arrived(c: Context, id: String, plannedMs: Long?, plannedRealMs: Long?, now: Long = System.currentTimeMillis(),
                       run: (JSONObject) -> Unit = { start(c, it, scheduled = true) }) {
    val scenes = RemoteCompanionStore.scenes(c)
    val scene = (0 until scenes.length()).mapNotNull { scenes.optJSONObject(it) }.firstOrNull { it.optString("id") == id } ?: return
    if (scene.optJSONObject("schedule")?.optBoolean("enabled") != true) return
    if (validate(JSONArray().put(scene)).valid) arm(c, scene, now)
    if (plannedMs == null) { run(scene); return }
    val real = SystemClock.elapsedRealtime()
    if (!inTime(now - plannedMs, plannedRealMs?.let { real - it })) {
      Log.i(TAG, "a scene was left out: its alarm was planned ${(now - plannedMs) / 60_000L} min before now")
      return
    }
    val plan = ScenePlan(plannedMs, plannedRealMs ?: (real - (now - plannedMs)), SceneAlarmNotes.boot(c))
    if (SceneAlarmNotes.ran(c, id)?.sameRun(plan) == true) { Log.i(TAG, "a scene had this run already"); return }
    SceneAlarmNotes.noteRan(c, id, plan)
    run(scene)
  }
  /**
   * Whether a scene still runs [lateMs] after its time. Beyond [LATE_MS] it depends on why: [realLateMs], the lateness
   * by the clock nobody can set, is as large when Android held the alarm back, and much smaller when the clock jumped.
   * It is null when not known. A restart begins that clock anew, so it then reads as a jump.
   */
  internal fun inTime(lateMs: Long, realLateMs: Long?): Boolean = when {
    lateMs < 0L -> false
    lateMs <= LATE_MS -> true
    else -> realLateMs != null && lateMs <= HELD_BACK_MS && lateMs - realLateMs <= LATE_MS
  }
  internal fun nextTime(schedule: JSONObject, now: Long = System.currentTimeMillis()): Long {
    val days = schedule.getJSONArray("days")
    for (offset in 0..7) {
      val candidate = Calendar.getInstance().apply {
        timeInMillis = now
        add(Calendar.DATE, offset)
        set(Calendar.HOUR_OF_DAY, schedule.getInt("hour")); set(Calendar.MINUTE, schedule.getInt("minute")); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
      }
      val iso = (candidate.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1
      if (candidate.timeInMillis > now && (0 until days.length()).any { days.getInt(it) == iso }) return candidate.timeInMillis
    }
    error("invalid_schedule")
  }
}

/** Explicit alarms plus system reboot/time-change rearming; no exported scene action. */
class RemoteSceneReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
      runCatching { RemoteScenes.rearm(context) }; return
    }
    if (intent.action != "com.immortal.launcher.REMOTE_SCENE") return
    val id = intent.getStringExtra("id") ?: return
    val planned = intent.getLongExtra(RemoteScenes.EXTRA_PLANNED, 0L).takeIf { it > 0L }
    val plannedReal = intent.getLongExtra(RemoteScenes.EXTRA_PLANNED_REAL, 0L).takeIf { it > 0L }
    runCatching { RemoteScenes.arrived(context, id, planned, plannedReal) }
  }
}
