/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import com.immortal.launcher.FleetBackupArchive.PrefValue
import com.immortal.launcher.settings.SettingsSyncCatalog
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sealed settings backups over the fleet API (fleet token checked by [FleetRoutes] first).
 *
 * - `GET /backup/key` — the active backup key's id and any pending one. `POST /backup/key
 *   {"publicKey"}` — propose the Mac's backup public key; it waits for USB confirmation
 *   (`202 pending`) unless it is already the active key ([FleetBackupKeyStore]).
 * - `POST /backup/export {"keyId"?}` — this Portal's preferences, data files and household
 *   settings as one archive, sealed in memory to the enrolled key ([FleetBackupCrypto]). Nothing
 *   is written to storage, and the plaintext never leaves the process.
 * - `POST /backup/import {"op":"begin"}` — a one-time import key (RSA-3072, memory only, 5 min).
 *   `{"op":"apply","session","backup","crossDevice"?,"sameSerial"?,"dryRun"?}` — the archive's
 *   envelope with the data key re-wrapped to that one-time key. Opened, validated in full and
 *   scoped ([FleetBackupArchive.plan]) before anything is written. When a part can't be stored,
 *   the parts before it are put back ([write]); `restore_incomplete` when that fails too.
 *   `newerElsewhere` in the answer: entries other Portals may change again ([RestoredEntries]).
 *   With `"bringBackDeleted":true`, only for this Portal's own backup, what was deleted here since comes back on every
 *   Portal ([BroughtBack]); `broughtBack` says how many of each, in a dry run too, so the person can be asked first.
 *
 * The device binding guards against restoring one room's secrets onto another by mistake. It is
 * not a boundary against the fleet token, which could seal an archive of its own anyway.
 *
 * Rate-limited per route ([FleetBackupLimiter]) and one export or import at a time.
 */
internal class FleetBackupRoutes(
    private val context: Context,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val platform: Platform = AndroidPlatform,
) {
  /** The Android pieces the routes use, replaceable so the routes run in JVM tests. */
  interface Platform {
    fun androidId(c: Context): String?
    fun log(message: String)
    /** The file's bytes (recovering an interrupted atomic write), or null when there is none. */
    fun read(file: File): ByteArray?
    fun write(file: File, bytes: ByteArray)
    fun household(c: Context): Map<String, Any>
    /** Who writes the new version of what is brought back; null while that can't be read. */
    fun selfId(c: Context): String? = ChoresFeature.selfId(c)
    fun householdWellFormed(key: String, value: Any?): Any?
    fun applyHousehold(c: Context, values: Map<String, Any>): Set<String>
    /** Runs [write], which restores settings, so that the household sync takes none for a change made here. [ledger]: the backup's. */
    fun <T> restoringSettings(c: Context, ledger: String?, write: () -> T): T = write()
    /** What was saved about past announcements is the backup's now, so what is due already must not ring. */
    fun announcementsRestored(c: Context) = ReminderAlerts.onChanged(c, ReminderStore.Source.RESTORE)
  }

  object AndroidPlatform : Platform {
    override fun androidId(c: Context): String? = Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID)
    override fun log(message: String) { Log.i(TAG, message) }
    override fun read(file: File): ByteArray? = try {
      AtomicFile(file).openRead().use { input ->
        if (input.channel.size() > FleetBackupArchive.MAX_DATA_FILE_BYTES) throw FleetBackupArchive.ArchiveException("backup_too_large")
        input.readBytes()
      }
    } catch (_: FileNotFoundException) {
      null
    }
    override fun write(file: File, bytes: ByteArray) {
      file.parentFile?.mkdirs()
      val atomic = AtomicFile(file)
      val out = atomic.startWrite()
      try {
        out.write(bytes)
        atomic.finishWrite(out)
      } catch (t: Throwable) {
        atomic.failWrite(out)
        throw t
      }
    }
    override fun <T> restoringSettings(c: Context, ledger: String?, write: () -> T): T = SettingsSync.restoring(c, ledger, write)
    override fun household(c: Context): Map<String, Any> = SettingsSyncCatalog.household.read(c)
    override fun householdWellFormed(key: String, value: Any?): Any? = SettingsSyncCatalog.household.wellFormed(key, value)
    override fun applyHousehold(c: Context, values: Map<String, Any>): Set<String> = SettingsSyncCatalog.household.apply(c, values)
  }

  private val limiter = FleetBackupLimiter(clock = clock)
  private val busy = AtomicBoolean(false)
  private val random = SecureRandom()
  private var pending: ImportSession? = null

  private class ImportSession(val id: String, val key: PrivateKey, val expiresAt: Long)

  fun handle(req: FleetHttpServer.Request): FleetHttpServer.Response {
    val allowed = when (req.path) {
      KEY_PATH -> req.method == "GET" || req.method == "POST"
      EXPORT_PATH, IMPORT_PATH -> req.method == "POST"
      else -> return resp(404, err("not_found"))
    }
    if (!allowed) return resp(405, err("method_not_allowed"))
    // An import's two steps follow each other at once, so each step is limited on its own.
    if (req.path != IMPORT_PATH) limited(req.path + ":" + req.method)?.let { return it }
    return try {
      when (req.path) {
        KEY_PATH -> if (req.method == "GET") keyStatus() else enrol(req)
        EXPORT_PATH -> exclusive { export(req) }
        else -> importBackup(req)
      }
    } catch (_: FleetHttpServer.RequestBodyTooLarge) {
      resp(413, err("backup_too_large"))
    } catch (e: FleetBackupCrypto.SealException) {
      resp(statusFor(e.code), err(e.code))
    } catch (e: FleetBackupArchive.ArchiveException) {
      resp(statusFor(e.code), err(e.code))
    } catch (t: Throwable) {
      // Only the type: a message could quote archive content.
      platform.log("backup route failed (${t.javaClass.simpleName})")
      resp(500, err("backup_failed"))
    }
  }

  // --- key --------------------------------------------------------------------------------

  private fun keyStatus(): FleetHttpServer.Response {
    val spki = FleetBackupKeyStore.get(context)
    return resp(200, ok().put("enrolled", spki != null)
        .put("keyId", spki?.let(FleetBackupCrypto::keyId) ?: JSONObject.NULL)
        .put("pendingKeyId", FleetBackupKeyStore.pending(context)?.let(FleetBackupCrypto::keyId) ?: JSONObject.NULL))
  }

  private fun enrol(req: FleetHttpServer.Request): FleetHttpServer.Response {
    val body = parseJson(req.bodyText(SMALL_BODY)) ?: return resp(400, err("bad_json"))
    val spki = decode(body.opt("publicKey")) ?: return resp(400, err("bad_public_key"))
    FleetBackupCrypto.parsePublicKey(spki)
    val outcome = FleetBackupKeyStore.enrol(context, spki)
    if (outcome == FleetBackupKeyStore.Outcome.MISMATCH) {
      val current = FleetBackupKeyStore.get(context)?.let(FleetBackupCrypto::keyId)
      return resp(409, err("backup_key_mismatch").put("keyId", current ?: JSONObject.NULL))
    }
    platform.log("backup key ${outcome.name.lowercase()}")
    val reply = ok().put("result", outcome.name.lowercase()).put("keyId", FleetBackupCrypto.keyId(spki))
    // Pending: activate it over USB (FleetBackupKeyAdbReceiver) by this id.
    return if (outcome == FleetBackupKeyStore.Outcome.PENDING) resp(202, reply.put("confirm", "usb")) else resp(200, reply)
  }

  // --- export -----------------------------------------------------------------------------

  private fun export(req: FleetHttpServer.Request): FleetHttpServer.Response {
    val body = req.bodyText(SMALL_BODY).let { if (it.isBlank()) JSONObject() else parseJson(it) } ?: return resp(400, err("bad_json"))
    val spki = FleetBackupKeyStore.get(context) ?: return resp(409, err("backup_key_not_enrolled"))
    val keyId = FleetBackupCrypto.keyId(spki)
    if (body.has("keyId") && body.opt("keyId") != keyId) {
      return resp(409, err("backup_key_mismatch").put("keyId", keyId))
    }
    val device = deviceId() ?: return resp(503, err("device_identity_unavailable"))
    val (versionCode, versionName) = appVersion()
    val (files, unreadable) = collectFiles()
    val archive = FleetBackupArchive.Archive(device, System.currentTimeMillis(), versionCode, versionName,
        collectPrefs(), files, platform.household(context))
    val plain = FleetBackupArchive.encode(archive)
    try {
      if (plain.size > FleetBackupArchive.MAX_PLAIN_BYTES) return resp(413, err("backup_too_large"))
      // An export this Portal's own import would refuse is worthless; check before sealing.
      FleetBackupArchive.decode(plain, platform::householdWellFormed)
      val header = JSONObject().put("format", FleetBackupCrypto.FORMAT).put("version", FleetBackupCrypto.VERSION)
          .put("alg", FleetBackupCrypto.ALG).put("keyId", keyId).put("device", device)
          .put("createdAt", archive.createdAt).put("versionCode", versionCode)
          .toString().toByteArray(Charsets.UTF_8)
      val sealed = FleetBackupCrypto.seal(plain, header, FleetBackupCrypto.parsePublicKey(spki))
      platform.log("backup exported: ${archive.prefs.size} preference files, ${archive.files.size} data files")
      return resp(200, ok().put("keyId", keyId).put("device", device).put("backup", sealed.toJson())
          .put("summary", JSONObject().put("prefFiles", archive.prefs.size).put("dataFiles", archive.files.size)
              .put("householdSettings", archive.household.size)
              .apply { if (unreadable.isNotEmpty()) put("unreadable", JSONArray(unreadable)) }))
    } finally {
      plain.fill(0)
    }
  }

  private fun collectPrefs(): Map<String, Map<String, PrefValue>> {
    val dir = File(context.applicationInfo.dataDir, "shared_prefs")
    val names = dir.list().orEmpty().filter { it.endsWith(".xml") }.map { it.removeSuffix(".xml") }
        .filter(FleetBackupArchive::isExportablePref).sorted()
    if (names.size > FleetBackupArchive.MAX_PREF_FILES) throw FleetBackupArchive.ArchiveException("backup_too_large")
    val collected = names.associateWith { name ->
      val out = sortedMapOf<String, PrefValue>()
      context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (key, raw) ->
        if (SavedRows.isKept(key)) return@forEach
        val value = FleetBackupArchive.prefValue(raw)
        if (value != null && key.isNotEmpty() && key.length <= FleetBackupArchive.MAX_KEY_CHARS) out[key] = value
      }
      out
    }
    return withHouseholdKey(collected)
  }

  /**
   * The household key is sealed to this Portal's Keystore, not in prefs, so a backup would miss it.
   * Carry it in its old prefs form (inside the sealed archive), so a restore brings it back as before.
   */
  private fun withHouseholdKey(prefs: Map<String, Map<String, PrefValue>>): Map<String, Map<String, PrefValue>> {
    val key = HouseholdKey.get(context) ?: return prefs
    val entry = HouseholdKey.PLAIN_KEY to PrefValue.Str(HouseholdKey.toHex(key))
    key.fill(0)
    val household = (prefs[HouseholdKey.PREFS].orEmpty() + entry).toSortedMap()
    return (prefs + (HouseholdKey.PREFS to household)).toSortedMap()
  }

  /** The data files, and the paths of those left out because no restore could read them. */
  private fun collectFiles(): Pair<Map<String, ByteArray>, List<String>> {
    val out = sortedMapOf<String, ByteArray>()
    val unreadable = ArrayList<String>()
    for (path in FleetBackupArchive.DATA_FILES) {
      val bytes = platform.read(dataFile(path)) ?: continue
      if (runCatching { storeStep(path, bytes, System.currentTimeMillis(), by = null) }.isSuccess) out[path] = bytes
      else unreadable += path
    }
    return out to unreadable
  }

  // --- import -----------------------------------------------------------------------------

  private fun importBackup(req: FleetHttpServer.Request): FleetHttpServer.Response {
    val body = parseJson(req.bodyText(MAX_IMPORT_BODY)) ?: return resp(400, err("bad_json"))
    val op = body.optString("op")
    if (op != "begin" && op != "apply") return resp(400, err("bad_op"))
    limited("$IMPORT_PATH:$op")?.let { return it }
    return if (op == "begin") begin() else exclusive { apply(body) }
  }

  private fun limited(key: String): FleetHttpServer.Response? = limiter.acquire(key)?.let { wait ->
    FleetHttpServer.Response.json(429, err("backup_rate_limited").put("retryAfterSec", wait).toString(),
        mapOf("Retry-After" to wait.toString()))
  }

  private fun begin(): FleetHttpServer.Response {
    val pair = FleetBackupCrypto.newImportKeyPair()
    val id = FleetBackupCrypto.hex(ByteArray(16).also(random::nextBytes))
    synchronized(this) { pending = ImportSession(id, pair.private, clock() + SESSION_MS) }
    return resp(200, ok().put("session", id).put("publicKey", FleetBackupCrypto.b64(pair.public.encoded))
        .put("expiresInSec", SESSION_MS / 1000))
  }

  private fun apply(body: JSONObject): FleetHttpServer.Response {
    val session = synchronized(this) {
      pending?.takeIf { it.id == body.optString("session") }?.also { pending = null }
    } ?: return resp(409, err("import_session_unknown"))
    if (clock() > session.expiresAt) return resp(410, err("import_session_expired"))
    val envelope = FleetBackupCrypto.parseEnvelope(body.optJSONObject("backup"), MAX_SEALED_BYTES)
    val headerDevice = envelope.headerJson().opt("device")
    val plain = FleetBackupCrypto.open(envelope, session.key, FleetBackupArchive.MAX_PLAIN_BYTES)
    val archive = try {
      FleetBackupArchive.decode(plain, platform::householdWellFormed)
    } finally {
      plain.fill(0)
    }
    if (archive.device != headerDevice) throw FleetBackupArchive.ArchiveException("bad_archive")
    val here = deviceId() ?: return resp(503, err("device_identity_unavailable"))
    val crossDevice = body.opt("crossDevice") == true
    val confirmed = body.opt("sameSerial") == true
    if (crossDevice && confirmed) return resp(400, err("bad_scope"))
    val plan = FleetBackupArchive.plan(archive, here, crossDevice, operatorConfirmed = confirmed)
    val bringBack = body.opt("bringBackDeleted") == true
    if (bringBack && crossDevice) return resp(400, err("bad_scope"))
    val by = if (bringBack) idIn(plan.files) ?: platform.selfId(context) ?: return resp(503, err("companion_storage_unavailable")) else null
    val stores = storesOf(plan.files, archive.createdAt, by)
    val result = ok().put("sameDevice", archive.device == here).put("plan", plan.summary())
    if (body.opt("dryRun") == true) {
      if (bringBack) result.put("broughtBack", broughtBack(stores.mapValues { it.value.deletedHere() }))
          .put("notBroughtBack", stores.values.sumOf { it.leftDeleted() })
      return resp(200, result.put("dryRun", true))
    }
    val written = write(plan, stores)
    platform.log("backup imported: ${plan.prefs.size} preference files, ${plan.files.size} data files, " +
        "${plan.household.size} household settings (sameDevice=${archive.device == here})")
    if (bringBack) {
      result.put("broughtBack", broughtBack(written.broughtBack)).put("notBroughtBack", written.leftDeleted)
      platform.log("backup import brought back ${written.broughtBack.values.sum()} entries deleted here")
    }
    return resp(200, result.put("dryRun", false).put("applied", written.applied)
        .put("newerElsewhere", written.newerElsewhere).put("rebootRecommended", true))
  }

  /** The id this Portal has once [files] are restored: after a reinstall not the one it has now. Null without one. */
  private fun idIn(files: Map<String, ByteArray>): String? = files[COMPANION]?.let { bytes ->
    runCatching {
      JSONObject(String(bytes, Charsets.UTF_8)).optString("deviceId").takeIf { UUID.fromString(it).toString() == it }
    }.getOrNull()
  }

  private fun broughtBack(counts: Map<String, Int>): JSONObject = JSONObject().put("chores", counts[CHORES] ?: 0)
      .put("list", counts[LIST] ?: 0).put("reminders", counts[REMINDERS] ?: 0)

  /** How to restore one store, and how many entries that would bring back or leave ([BroughtBack]; 0 when nobody asked for it). */
  internal class Step(val deletedHere: () -> Int, val leftDeleted: () -> Int, val run: () -> Restored)

  /** One store restored: [RestoredEntries] of it, how many it brought back and left, and what puts back what it had. */
  internal class Restored(val newerElsewhere: Int, val broughtBack: Int, val leftDeleted: Int, val undo: () -> Unit)

  internal class Written(val applied: JSONObject, val newerElsewhere: Int, val broughtBack: Map<String, Int>, val leftDeleted: Int)

  /**
   * How to restore those of [files] a store keeps in memory: through the store, or it would go on showing its old
   * entries and save them over the file. All are read here, so one that can't be is refused before anything is written.
   * Reminders come last: once restored, those already due are over, and nothing after them can fail and call them back.
   * [by]: this Portal, when what was deleted here is to come back; else null.
   */
  internal fun storesOf(files: Map<String, ByteArray>, madeMs: Long, by: String?): Map<String, Step> {
    val steps = LinkedHashMap<String, Step>()
    for (path in listOf(CHORES, LIST, REMINDERS)) {
      val bytes = files[path] ?: continue
      val found = try {
        storeStep(path, bytes, madeMs, by)
      } catch (_: Exception) {
        throw FleetBackupArchive.ArchiveException("bad_data_file")
      }
      if (found != null) steps[path] = found
    }
    return steps
  }

  /** Null when no store keeps [path]. Throws when [bytes] aren't what its store saves. */
  private fun storeStep(path: String, bytes: ByteArray, madeMs: Long, by: String?): Step? {
    // One time for counting and restoring alike.
    val at = HouseholdListStore.clock()
    val now = ReminderStore.clock()
    return when (path) {
      CHORES -> step(ChoreStore.fromBackup(bytes), ChoreStore::current, ChoreStore::restore,
          { c: Context, before: ChoreState -> ChoreStore.restore(c, before) }, RestoredEntries::chores,
          by?.let { me -> { saved: ChoreState, here: ChoreState -> BroughtBack.chores(saved, here, me) } })
      LIST -> step(HouseholdListStore.fromBackup(bytes, madeMs), HouseholdListStore::current, HouseholdListStore::restore,
          { c: Context, before: HouseholdListState -> HouseholdListStore.restore(c, before) }, RestoredEntries::list,
          by?.let { me -> { saved: HouseholdListState, here: HouseholdListState -> BroughtBack.list(saved, here, me, at) } })
      REMINDERS -> step(ReminderStore.fromBackup(bytes), ReminderStore::current, ReminderStore::restore,
          ReminderStore::putBack, { before: ReminderState, saved: ReminderState -> RestoredEntries.reminders(before, saved, now) },
          by?.let { me -> { saved: ReminderState, here: ReminderState -> BroughtBack.reminders(saved, here, me, now) } })
      else -> null
    }
  }

  private fun <S> step(
      saved: S, current: (Context) -> S, restore: (Context, S, ((S) -> S)?) -> S, putBack: (Context, S) -> S,
      newer: (S, S) -> Int, bringBack: ((S, S) -> BroughtBack.Result<S>)?,
  ): Step = Step(
      deletedHere = { bringBack?.invoke(saved, current(context))?.count ?: 0 },
      leftDeleted = { bringBack?.invoke(saved, current(context))?.left ?: 0 },
      run = {
        // From what the store has at that moment, not from what a dry run saw.
        val before = restore(context, saved, bringBack?.let { bring -> { here: S -> bring(saved, here).state } })
        val brought = bringBack?.invoke(saved, before)
        Restored(newer(before, brought?.state ?: saved), brought?.count ?: 0, brought?.left ?: 0,
            undo = { putBack(context, before) })
      })

  /**
   * Writes [plan]. Every input is already validated, so a failure here is a storage failure; what was written before it
   * is then put back, the last first. A part that can't be is told apart: `restore_incomplete`, and not just failed.
   */
  internal fun write(plan: FleetBackupArchive.Plan, stores: Map<String, Step>): Written {
    val ledger = plan.prefs[SettingsSyncStore.PREFS]?.get(SettingsSyncStore.KEY) as? PrefValue.Str
    return platform.restoringSettings(context, ledger?.v) { writeOrUndo(plan, stores) }
  }

  private fun writeOrUndo(plan: FleetBackupArchive.Plan, stores: Map<String, Step>): Written {
    val undo = ArrayList<() -> Unit>()
    try {
      return write(plan, stores, undo)
    } catch (t: Throwable) {
      val left = undo.asReversed().count { back ->
        runCatching(back).onFailure { platform.log("backup import: a part couldn't be put back (${it.javaClass.simpleName})") }.isFailure
      }
      if (left == 0) throw t
      platform.log("backup import failed (${t.javaClass.simpleName}) and $left parts stayed as restored")
      throw FleetBackupArchive.ArchiveException(INCOMPLETE)
    }
  }

  private fun write(plan: FleetBackupArchive.Plan, stores: Map<String, Step>, undo: MutableList<() -> Unit>): Written {
    var prefFiles = 0
    val ledger = prefsNow(AlarmLedgerStore.PREFS)
    undo.add {
      putPrefs(AlarmLedgerStore.PREFS, ledger)
      AlarmLedgerStore.load(context)
    }
    val key = if (HouseholdKey.PREFS in plan.prefs) HouseholdKey.get(context) else null
    var adopted = false
    undo.add { if (adopted) putKeyBack(key) }
    // One restored as on must not stay off because of something this Portal remembers. Before the files: the archive's own
    // ledger, if it has one, knows what was off when the backup was made.
    for ((name, id) in listOf(AlarmConfig.PREFS to MoreAlarms.MAIN_ID, SunriseConfig.PREFS to WakeLightState.LEDGER_ID))
      if ((plan.prefs[name]?.get("enabled") as? PrefValue.Bool)?.v == true) AlarmLedgerStore.turnOn(context, id)
    MoreAlarms.decode((plan.prefs[MoreAlarms.PREFS]?.get(MoreAlarms.KEY) as? PrefValue.Str)?.v)
        .filter { it.config.enabled }.forEach { AlarmLedgerStore.turnOn(context, it.id) }
    plan.prefs.forEach { (name, values) ->
      // Saved alarms are never empty: that backup was made while they couldn't be read. The ones here stay.
      if (values.isEmpty() && name in listOf(AlarmConfig.PREFS, MoreAlarms.PREFS, SunriseConfig.PREFS)) return@forEach
      // The settings sync keeps its ledger in memory and fits it to the restored settings itself.
      if (name == SettingsSyncStore.PREFS) {
        prefFiles++
        return@forEach
      }
      // Through the SharedPreferences API, so the in-memory copy the app reads changes with the
      // file and a later commit elsewhere can't write the old values back.
      val before = prefsNow(name)
      undo.add { putPrefs(name, before) }
      putPrefs(name, values)
      prefFiles++
    }
    // The household key lives sealed outside prefs; take over (or drop) whatever the restore put there.
    if (HouseholdKey.PREFS in plan.prefs) {
      adopted = true
      HouseholdKey.adoptRestored(context)
    }
    // Under the companion store's lock, so no reader can re-memoize its identity mid-replacement.
    synchronized(RemoteCompanionStore.mutationLock) {
      plan.files.filterKeys { it !in stores }.forEach { (path, bytes) ->
        val file = dataFile(path)
        val before = platform.read(file)
        undo.add { putFileBack(file, before) }
        platform.write(file, bytes)
      }
      RemoteCompanionStore.forgetCachedId()
    }
    if (plan.household.isNotEmpty()) {
      val before = platform.household(context).filterKeys { it in plan.household }
      undo.add { platform.applyHousehold(context, before) }
    }
    val settings = if (plan.household.isEmpty()) 0 else platform.applyHousehold(context, plan.household).size
    // After all else that can fail: these are on screen, and on their way to the other Portals, at once.
    var newer = 0
    var left = 0
    val back = HashMap<String, Int>()
    for ((path, step) in stores) {
      val restored = step.run()
      undo.add(restored.undo)
      newer += restored.newerElsewhere
      back[path] = restored.broughtBack
      left += restored.leftDeleted
    }
    // Last, as it can't be undone. Restored reminders tell it themselves.
    if (ReminderAlerts.PREFS in plan.prefs && REMINDERS !in stores) platform.announcementsRestored(context)
    return Written(JSONObject().put("prefFiles", prefFiles).put("dataFiles", plan.files.size)
        .put("householdSettings", settings), newer, back, left)
  }

  private fun prefsNow(name: String): Map<String, PrefValue> {
    val out = LinkedHashMap<String, PrefValue>()
    context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (key, raw) ->
      FleetBackupArchive.prefValue(raw)?.let { out[key] = it }
    }
    return out
  }

  /** The preferences [name] hold just [values] afterwards. */
  private fun putPrefs(name: String, values: Map<String, PrefValue>) {
    val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
    values.forEach { (key, value) ->
      when (value) {
        is PrefValue.Str -> editor.putString(key, value.v)
        is PrefValue.IntV -> editor.putInt(key, value.v)
        is PrefValue.LongV -> editor.putLong(key, value.v)
        is PrefValue.FloatV -> editor.putFloat(key, value.v)
        is PrefValue.Bool -> editor.putBoolean(key, value.v)
        is PrefValue.StrSet -> editor.putStringSet(key, value.v)
      }
    }
    if (!editor.commit()) throw IllegalStateException("preference file not stored")
  }

  /** Runs after the old preferences are back. */
  private fun putKeyBack(key: ByteArray?) {
    if (key == null) HouseholdKey.adoptRestored(context)
    else if (!HouseholdKey.set(context, key)) throw IllegalStateException("household key not stored")
  }

  private fun putFileBack(file: File, before: ByteArray?) = synchronized(RemoteCompanionStore.mutationLock) {
    if (before == null) file.delete() else platform.write(file, before)
    RemoteCompanionStore.forgetCachedId()
  }

  // --- helpers ----------------------------------------------------------------------------

  private inline fun exclusive(block: () -> FleetHttpServer.Response): FleetHttpServer.Response {
    if (!busy.compareAndSet(false, true)) return resp(409, err("backup_busy"))
    try {
      return block()
    } finally {
      busy.set(false)
    }
  }

  /** Stable across reinstalls with the same signing key; hashed so the raw id never leaves. */
  private fun deviceId(): String? = platform.androidId(context)?.takeIf { it.isNotBlank() }?.let { deviceIdOf(it) }

  private fun dataFile(path: String): File {
    val (root, name) = path.split('/', limit = 2)
    return File(if (root == "no_backup") context.noBackupFilesDir else context.filesDir, name)
  }

  private fun appVersion(): Pair<Long, String> = runCatching {
    @Suppress("DEPRECATION")
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    @Suppress("DEPRECATION")
    val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    code to (info.versionName ?: "")
  }.getOrDefault(0L to "")

  private fun decode(raw: Any?): ByteArray? =
      (raw as? String)?.takeIf { it.length <= 4096 }?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }

  private fun ok(): JSONObject = JSONObject().put("ok", true)
  private fun err(code: String): JSONObject = JSONObject().put("ok", false).put("error", code)
  private fun parseJson(s: String): JSONObject? = runCatching { JSONObject(s) }.getOrNull()
  private fun resp(status: Int, obj: JSONObject) = FleetHttpServer.Response(status, obj.toString())

  companion object {
    private const val TAG = "HearthpaneBackup"
    const val KEY_PATH = "/backup/key"
    const val EXPORT_PATH = "/backup/export"
    const val IMPORT_PATH = "/backup/import"
    val PATHS = setOf(KEY_PATH, EXPORT_PATH, IMPORT_PATH)
    private const val COMPANION = "no_backup/remote-companion.json"
    private const val CHORES = "files/household_chores.json"
    private const val REMINDERS = "files/household_reminders.json"
    private const val LIST = "files/household_list.json"
    private const val INCOMPLETE = "restore_incomplete"
    private const val SMALL_BODY = 16 * 1024
    const val MAX_IMPORT_BODY = 12 * 1024 * 1024
    private const val MAX_SEALED_BYTES = FleetBackupArchive.MAX_PLAIN_BYTES + 64 * 1024
    const val SESSION_MS = 5 * 60_000L

    fun deviceIdOf(androidId: String): String = FleetBackupCrypto.hex(
        MessageDigest.getInstance("SHA-256").digest("hearthpane-backup-device-v1|$androidId".toByteArray(Charsets.UTF_8))).take(32)

    internal fun statusFor(code: String): Int = when (code) {
      "backup_too_large" -> 413
      "different_device", "backup_key_mismatch" -> 409
      "wrong_key", "seal_broken" -> 422
      INCOMPLETE -> 500
      else -> 400
    }
  }
}
