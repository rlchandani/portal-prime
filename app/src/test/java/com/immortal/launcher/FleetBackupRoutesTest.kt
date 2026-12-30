/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.pm.ApplicationInfo
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import java.security.spec.MGF1ParameterSpec
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** The `/backup/…` routes end to end, on in-memory preferences and a temporary data directory. */
class FleetBackupRoutesTest {
  private val dataDir = Files.createTempDirectory("backup-routes").toFile()
  private val prefs = HashMap<String, ScreensaverTestPrefs>()
  private var androidId: String? = "a1b2c3d4e5f60718"
  private var now = 1_000_000L
  private var selfId: String? = "Kitchen"
  private val household = HashMap<String, Any>(mapOf("screensaver.shuffle" to true))
  private val appliedHousehold = ArrayList<Map<String, Any>>()

  private var announcementsRestored = 0
  private var householdFails = false // once
  /** The backup's ledger and one setting, before and after each restore as the settings sync sees it. */
  private val restoring = ArrayList<Pair<String?, Int?>>()
  private fun lux(): Int? = prefs["immortal_screensaver"]?.getInt("dark_room_lux", 0)

  private val platform = object : FleetBackupRoutes.Platform {
    override fun androidId(c: Context) = androidId
    override fun log(message: String) = Unit
    override fun selfId(c: Context) = selfId
    override fun read(file: File) = file.takeIf { it.isFile }?.readBytes()
    override fun write(file: File, bytes: ByteArray) { file.parentFile?.mkdirs(); file.writeBytes(bytes) }
    override fun household(c: Context): Map<String, Any> = HashMap(household)
    override fun householdWellFormed(key: String, value: Any?) = value.takeIf { key.startsWith("screensaver.") }
    override fun applyHousehold(c: Context, values: Map<String, Any>): Set<String> {
      if (householdFails) { householdFails = false; throw IOException("disk full") }
      appliedHousehold.add(values)
      return values.keys
    }
    override fun announcementsRestored(c: Context) { announcementsRestored++ }
    override fun <T> restoringSettings(c: Context, ledger: String?, write: () -> T): T {
      restoring += ledger to lux()
      return try { write() } finally { restoring += ledger to lux() }
    }
  }

  private val context: Context = mock(Context::class.java).also { c ->
    val info = mock(ApplicationInfo::class.java)
    info.dataDir = dataDir.absolutePath
    `when`(c.applicationInfo).thenReturn(info)
    `when`(c.applicationContext).thenReturn(c)
    `when`(c.filesDir).thenReturn(File(dataDir, "files"))
    `when`(c.noBackupFilesDir).thenReturn(File(dataDir, "no_backup"))
    `when`(c.getSharedPreferences(anyString(), anyInt())).thenAnswer { call ->
      prefs.getOrPut(call.getArgument(0)) { ScreensaverTestPrefs() }
    }
  }

  /** The name of a file the disk has no room for. */
  private var noRoomFor: String? = null
  private var whenFull: () -> Unit = {}

  @Before fun start() {
    StoresOnDisk.restart()
    HouseholdListStore.clock = { 5_000L }
  }

  @After fun stop() {
    StoresOnDisk.restart()
    HouseholdListStore.clock = System::currentTimeMillis
  }

  private fun <T> onDisk(block: () -> T): T =
      StoresOnDisk.use(refused = { file -> (file.name == noRoomFor).also { if (it) whenFull() } }, block = block)

  private val routes = FleetBackupRoutes(context, clock = { now }, platform = platform)

  private fun seedPrefs(name: String, values: Map<String, Any?>) {
    File(dataDir, "shared_prefs").mkdirs()
    File(dataDir, "shared_prefs/$name.xml").writeText("<map />")
    prefs[name] = ScreensaverTestPrefs(values)
  }

  private fun call(method: String, path: String, body: JSONObject? = null, advanceMs: Long = 3_000): Pair<Int, JSONObject> {
    now += advanceMs // past the per-route minimum gap
    val bytes = body?.toString()?.toByteArray() ?: ByteArray(0)
    val req = FleetHttpServer.Request(method, path, "", emptyMap(), ByteArrayInputStream(bytes), bytes.size)
    val response = onDisk { routes.handle(req) }
    return response.status to JSONObject(String(response.jsonBytes!!))
  }

  private fun enrol(keys: KeyPair = MAC) =
      call("POST", "/backup/key", JSONObject().put("publicKey", b64(keys.public.encoded)))

  /** Fleet enrolment plus the USB confirmation the adb receiver performs. */
  private fun enrolAndConfirm() {
    assertEquals(202, enrol().first)
    assertTrue(FleetBackupKeyStore.confirm(context, FleetBackupCrypto.keyId(MAC.public.encoded)))
  }

  private fun seedPortal() {
    seedPrefs("immortal_screensaver", mapOf("dark_room_lux" to 7, "face" to "flip", "scale" to 0.5f,
        "last" to 99L, "shuffle" to true, "tags" to setOf("a", "b")))
    seedPrefs("immortal_household", mapOf("k" to "ab".repeat(32)))
    seedPrefs("remote_pairing", mapOf("sessions" to setOf("phone-session-token")))
    seedPrefs("fleet_agent", mapOf("token" to "fleet-token-must-stay"))
    File(dataDir, "files").mkdirs()
    listFile.writeText(json(MILK))
  }

  private val listFile get() = File(dataDir, "files/household_list.json")
  private val choresFile get() = File(dataDir, "files/household_chores.json")

  private fun json(s: HouseholdListState): String = HouseholdListCodec.encodeState(s).toString()
  private fun json(s: ChoreState): String = ChoreCodec.encodeState(s).toString()

  private fun list(): HouseholdListState = onDisk { HouseholdListStore.current(context) }
  private fun chores(): ChoreState = onDisk { ChoreStore.current(context) }
  private fun savedList(): HouseholdListState? {
    StoresOnDisk.saved()
    return HouseholdListCodec.decodeState(JSONObject(listFile.readText()), nowMs = 0L)
  }

  /** Export, then open the archive as the Mac would. */
  private fun exportAndOpen(): Pair<JSONObject, ByteArray> {
    val (status, body) = call("POST", "/backup/export", JSONObject().put("keyId", FleetBackupCrypto.keyId(MAC.public.encoded)))
    assertEquals(body.toString(), 200, status)
    val envelope = FleetBackupCrypto.parseEnvelope(body.getJSONObject("backup"), 1 shl 24)
    return body to FleetBackupCrypto.open(envelope, MAC.private, 1 shl 24)
  }

  /** The Mac's half of an import: unwrap the data key and re-wrap it to the Portal's one-time key. */
  private fun importBody(backup: JSONObject, crossDevice: Boolean = false, dryRun: Boolean = false): JSONObject {
    val (status, begin) = call("POST", "/backup/import", JSONObject().put("op", "begin"))
    assertEquals(200, status)
    val portal = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(begin.getString("publicKey"))))
    val oaep = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)
    val dataKey = Cipher.getInstance("RSA/ECB/OAEPPadding").apply { init(Cipher.DECRYPT_MODE, MAC.private, oaep) }
        .doFinal(Base64.getDecoder().decode(backup.getString("wrappedKey")))
    val rewrapped = Cipher.getInstance("RSA/ECB/OAEPPadding").apply { init(Cipher.ENCRYPT_MODE, portal, oaep) }.doFinal(dataKey)
    return JSONObject().put("op", "apply").put("session", begin.getString("session"))
        .put("backup", JSONObject(backup.toString()).put("wrappedKey", b64(rewrapped)))
        .put("crossDevice", crossDevice).put("dryRun", dryRun)
  }

  @Test fun aFleetEnrolmentWaitsForUsbConfirmationThenTheActiveKeyWins() {
    assertEquals(false, call("GET", "/backup/key").second.getBoolean("enrolled"))
    val (status, body) = enrol()
    assertEquals(202, status)
    assertEquals("pending", body.getString("result"))
    val id = FleetBackupCrypto.keyId(MAC.public.encoded)
    assertEquals(id, call("GET", "/backup/key").second.getString("pendingKeyId"))
    seedPortal()
    assertEquals("backup_key_not_enrolled", call("POST", "/backup/export").second.getString("error"))
    assertFalse(FleetBackupKeyStore.confirm(context, FleetBackupCrypto.keyId(OTHER.public.encoded)))
    assertEquals(202, enrol(OTHER).first) // a later proposal replaces the pending one...
    assertFalse(FleetBackupKeyStore.confirm(context, id)) // ...so the old id no longer confirms
    enrol()
    assertTrue(FleetBackupKeyStore.confirm(context, id))
    assertEquals(true, call("GET", "/backup/key").second.getBoolean("enrolled"))
    assertEquals("unchanged", enrol().second.getString("result"))
    val (mismatch, refused) = enrol(OTHER)
    assertEquals(409, mismatch)
    assertEquals("backup_key_mismatch", refused.getString("error"))
    assertFalse(FleetBackupKeyStore.confirm(context, FleetBackupCrypto.keyId(OTHER.public.encoded)))
    assertEquals(id, call("GET", "/backup/key").second.getString("keyId"))
  }

  @Test fun forgettingTheKeyOverUsbAllowsANewOne() {
    enrolAndConfirm()
    assertTrue(FleetBackupKeyStore.forget(context))
    assertEquals(202, enrol(OTHER).first)
    assertTrue(FleetBackupKeyStore.confirm(context, FleetBackupCrypto.keyId(OTHER.public.encoded)))
    assertEquals(FleetBackupCrypto.keyId(OTHER.public.encoded), call("GET", "/backup/key").second.getString("keyId"))
  }

  @Test fun weakOrMalformedKeysAreRefused() {
    val small = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    assertEquals(400, enrol(small).first)
    assertEquals(400, call("POST", "/backup/key", JSONObject().put("publicKey", "%%")).first)
    assertEquals(400, call("POST", "/backup/key", JSONObject()).first)
    assertEquals(false, call("GET", "/backup/key").second.getBoolean("enrolled"))
  }

  @Test fun exportNeedsAnEnrolledMatchingKey() {
    seedPortal()
    assertEquals("backup_key_not_enrolled", call("POST", "/backup/export").second.getString("error"))
    enrolAndConfirm()
    val (status, body) = call("POST", "/backup/export", JSONObject().put("keyId", "0000000000000000"))
    assertEquals(409, status)
    assertEquals("backup_key_mismatch", body.getString("error"))
  }

  @Test fun theExportIsSealedAndCarriesPrefsButNeverTheFleetToken() {
    seedPortal()
    enrolAndConfirm()
    val (reply, plain) = exportAndOpen()
    assertFalse(reply.toString().contains("phone-session-token"))
    assertFalse(reply.toString().contains("ab".repeat(32)))
    val archive = FleetBackupArchive.decode(plain, platform::householdWellFormed)
    assertEquals(setOf("immortal_screensaver", "immortal_household", "remote_pairing"), archive.prefs.keys)
    assertEquals(FleetBackupArchive.PrefValue.IntV(7), archive.prefs.getValue("immortal_screensaver").getValue("dark_room_lux"))
    assertEquals(setOf("files/household_list.json"), archive.files.keys)
    assertEquals(mapOf("screensaver.shuffle" to true), archive.household)
    assertFalse(String(plain).contains("fleet-token-must-stay"))
    assertEquals(FleetBackupRoutes.deviceIdOf("a1b2c3d4e5f60718"), archive.device)
  }

  @Test fun aDamagedListKeptAsideStaysOutOfTheExport() {
    seedPortal()
    seedPrefs("immortal_cameras", mapOf("cameras" to "[]", "cameras_damaged" to "rtsp://user:secret@door.example", "cameras_damaged_at" to 5L))
    enrolAndConfirm()
    val archive = FleetBackupArchive.decode(exportAndOpen().second, platform::householdWellFormed)
    assertEquals(setOf("cameras"), archive.prefs.getValue("immortal_cameras").keys)
  }

  @Test fun sameDeviceImportRestoresPreferencesAndDataFiles() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    prefs.getValue("immortal_screensaver").edit().putInt("dark_room_lux", 12).putString("extra", "x").commit()
    prefs.getValue("fleet_agent").edit().putString("token", "fresh-token").commit()
    listFile.writeText(json(HouseholdListState()))
    val (status, body) = call("POST", "/backup/import", importBody(backup))
    assertEquals(body.toString(), 200, status)
    assertTrue(body.getBoolean("sameDevice"))
    assertEquals(3, body.getJSONObject("applied").getInt("prefFiles"))
    val screensaver = prefs.getValue("immortal_screensaver")
    assertEquals(7, screensaver.getInt("dark_room_lux", 0))
    assertFalse(screensaver.contains("extra")) // the file is restored as it was
    assertEquals(0.5f, screensaver.getFloat("scale", 0f))
    assertEquals(setOf("a", "b"), screensaver.getStringSet("tags", null))
    assertEquals("fresh-token", prefs.getValue("fleet_agent").getString("token", null))
    assertEquals(MILK, savedList())
    assertTrue(appliedHousehold.isEmpty())
  }

  /** Old settings with a ledger that knows the newer ones look like changes made here, and win everywhere. */
  @Test fun theSettingsSyncSeesTheWholeRestoreAndKeepsItsOwnLedger() {
    seedPortal()
    seedPrefs("immortal_settings_sync", mapOf("ledger" to "old"))
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    prefs.getValue("immortal_screensaver").edit().putInt("dark_room_lux", 12).commit()
    prefs.getValue("immortal_settings_sync").edit().putString("ledger", "new").commit()
    assertEquals(200, call("POST", "/backup/import", importBody(backup, dryRun = true)).first)
    assertTrue("a dry run restores nothing", restoring.isEmpty())
    val (status, body) = call("POST", "/backup/import", importBody(backup))
    assertEquals(body.toString(), 200, status)
    assertEquals(listOf<Pair<String?, Int?>>("old" to 12, "old" to 7), restoring)
    assertEquals("new", prefs.getValue("immortal_settings_sync").getString("ledger", null))
  }

  @Test fun aFailedRestoreIsPutBackBeforeTheSettingsSyncGoesOn() {
    seedPortal()
    enrolAndConfirm()
    val archive = FleetBackupArchive.decode(exportAndOpen().second, platform::householdWellFormed)
    prefs.getValue("immortal_screensaver").edit().putInt("dark_room_lux", 12).commit()
    householdFails = true
    val plan = FleetBackupArchive.Plan(archive.prefs, emptyMap(), archive.household, emptyList())
    assertTrue(onDisk { runCatching { routes.write(plan, emptyMap()) } }.isFailure)
    assertEquals("no ledger in that backup", listOf<Pair<String?, Int?>>(null to 12, null to 12), restoring)
  }

  @Test fun aRestoredListShowsAtOnceAndTheNextChangeKeepsIt() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    val milk = MILK.items.keys.single()
    onDisk { HouseholdListStore.edit(context) { HouseholdListOps.remove(it, milk, "Kitchen", 2_000L) } }
    assertTrue(list().live().isEmpty())
    val (status, body) = call("POST", "/backup/import", importBody(backup))
    assertEquals(body.toString(), 200, status)
    assertEquals(1, body.getJSONObject("applied").getInt("dataFiles"))
    assertEquals("The milk was removed since", 1, body.getInt("newerElsewhere"))
    assertEquals(MILK, list())
    onDisk { HouseholdListStore.edit(context) { HouseholdListOps.add(it, "Bread", "Kitchen", 3_000L) } }
    assertEquals(setOf("Milk", "Bread"), savedList()!!.live().map { it.text.value }.toSet())
  }

  @Test fun restoredAnnouncementsRingNothingOldEvenWithoutReminders() {
    seedPortal()
    enrolAndConfirm()
    val without = call("POST", "/backup/export").second.getJSONObject("backup")
    assertEquals(200, call("POST", "/backup/import", importBody(without)).first)
    assertEquals(0, announcementsRestored)
    seedPrefs("hearthpane_reminder_alerts", mapOf("announced" to setOf("rmilk0001@5")))
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    assertEquals(200, call("POST", "/backup/import", importBody(backup)).first)
    assertEquals(1, announcementsRestored)
  }

  @Test fun askedForWhatWasDeletedHereComesBackForGood() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    val milk = MILK.items.keys.single()
    onDisk { HouseholdListStore.edit(context) { HouseholdListOps.remove(it, milk, "Kitchen", 2_000L) } }
    val deleted = list()
    val asked = { dryRun: Boolean -> importBody(backup, dryRun = dryRun).put("bringBackDeleted", true) }
    val preview = call("POST", "/backup/import", asked(true)).second
    assertEquals(1, preview.getJSONObject("broughtBack").getInt("list"))
    assertEquals(0, preview.getJSONObject("broughtBack").getInt("reminders"))
    assertEquals("A dry run changes nothing", deleted, list())
    val (status, body) = call("POST", "/backup/import", asked(false))
    assertEquals(body.toString(), 200, status)
    assertEquals(1, body.getJSONObject("broughtBack").getInt("list"))
    assertEquals("It stays now", 0, body.getInt("newerElsewhere"))
    assertEquals(listOf("Milk"), HouseholdListMerge.merge(deleted, list()).live().map { it.text.value })
    assertEquals(list(), savedList())
  }

  @Test fun aChoreThatCannotComeBackIsTold() {
    seedPortal()
    choresFile.writeText(json(ChoreFixtures.state))
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    val added = ChoreFixtures.leo.copy(id = "kidnew", name = "Nia")
    val bed = ChoreFixtures.bed.copy(kid = added.id, seq = 3, deleted = true)
    onDisk { ChoreStore.update(context, ChoreStore.Source.LOCAL) { s ->
      s.copy(kids = s.kids + (added.id to added), chores = s.chores + (bed.id to bed)) to Unit
    } }
    for (dryRun in listOf(true, false)) {
      val body = call("POST", "/backup/import", importBody(backup, dryRun = dryRun).put("bringBackDeleted", true)).second
      assertEquals(0, body.getJSONObject("broughtBack").getInt("chores"))
      assertEquals(1, body.getInt("notBroughtBack"))
    }
  }

  /** Reinstalled since the backup, so the first restore also gives this Portal its old id back. */
  @Test fun askedForTwiceItStillWinsOverADeletionAnotherPortalHolds() {
    seedPortal()
    val id = "00000000-0000-4000-8000-000000000001"
    File(dataDir, "no_backup/remote-companion.json").apply { parentFile!!.mkdirs(); writeText("{\"deviceId\":\"$id\"}") }
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    onDisk { HouseholdListStore.edit(context) { HouseholdListOps.remove(it, MILK.items.keys.single(), "Living", 2_000L) } }
    val theirs = list()
    selfId = "00000000-0000-4000-8000-000000000002"
    for (count in listOf(1, 0)) {
      val (status, body) = call("POST", "/backup/import", importBody(backup).put("bringBackDeleted", true))
      assertEquals(body.toString(), 200, status)
      assertEquals(count, body.getJSONObject("broughtBack").getInt("list"))
      selfId = id
    }
    assertEquals(listOf("Milk"), HouseholdListMerge.merge(theirs, list()).live().map { it.text.value })
  }

  @Test fun nothingIsBroughtBackUnlessAskedFor() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    onDisk { HouseholdListStore.edit(context) { HouseholdListOps.remove(it, MILK.items.keys.single(), "Kitchen", 2_000L) } }
    val deleted = list()
    for (flag in listOf<Any?>(null, false, "true")) {
      val body = call("POST", "/backup/import", importBody(backup).put("bringBackDeleted", flag)).second
      assertFalse(body.has("broughtBack"))
      assertTrue(HouseholdListMerge.merge(deleted, list()).live().isEmpty())
    }
  }

  @Test fun bringingBackIsRefusedForAnotherPortalAndWithoutAnIdentity() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    assertEquals(400, call("POST", "/backup/import", importBody(backup, crossDevice = true).put("bringBackDeleted", true)).first)
    selfId = null
    assertEquals(503, call("POST", "/backup/import", importBody(backup).put("bringBackDeleted", true)).first)
    assertEquals(200, call("POST", "/backup/import", importBody(backup)).first)
  }

  @Test fun aBackupWithAListThatCannotBeReadChangesNothing() {
    seedPortal()
    listFile.writeText(json(MILK))
    enrolAndConfirm()
    val backup = withFile(exportAndOpen(), "files/household_list.json", "{\"items\":[\"milk\"]}")
    prefs.getValue("immortal_screensaver").edit().putInt("dark_room_lux", 12).commit()
    for (dryRun in listOf(true, false)) {
      val (status, body) = call("POST", "/backup/import", importBody(backup, dryRun = dryRun))
      assertEquals(400, status)
      assertEquals("bad_data_file", body.getString("error"))
    }
    assertEquals(12, prefs.getValue("immortal_screensaver").getInt("dark_room_lux", 0))
    assertEquals(MILK, list())
    assertEquals(MILK, savedList())
  }

  /** [exported] with [text] as the file [path], sealed again: a backup this build wouldn't make. */
  private fun withFile(exported: Pair<JSONObject, ByteArray>, path: String, text: String): JSONObject {
    val archive = FleetBackupArchive.decode(exported.second, platform::householdWellFormed)
    val changed = FleetBackupArchive.Archive(archive.device, archive.createdAt, archive.versionCode, archive.versionName,
        archive.prefs, archive.files + (path to text.toByteArray()), archive.household)
    val header = Base64.getDecoder().decode(exported.first.getJSONObject("backup").getString("header"))
    return FleetBackupCrypto.seal(FleetBackupArchive.encode(changed), header, MAC.public).toJson()
  }

  @Test fun anExportLeavesOutAListNoRestoreCouldReadAndNamesIt() {
    seedPortal()
    choresFile.writeText(json(ChoreFixtures.state))
    enrolAndConfirm()
    assertFalse(call("POST", "/backup/export").second.getJSONObject("summary").has("unreadable"))
    listFile.writeText("{\"items\":[\"milk\"]}")
    val (reply, plain) = exportAndOpen()
    val summary = reply.getJSONObject("summary")
    assertEquals("[\"files/household_list.json\"]", summary.getJSONArray("unreadable").toString().replace("\\/", "/"))
    assertEquals(1, summary.getInt("dataFiles"))
    assertEquals(setOf("files/household_chores.json"), FleetBackupArchive.decode(plain, platform::householdWellFormed).files.keys)
  }

  @Test fun aRestoreThatCannotBeUndoneSaysSo() {
    seedPortal()
    choresFile.writeText(json(ChoreFixtures.state))
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    val request = importBody(backup)
    noRoomFor = "household_list.json"
    whenFull = { prefs.getValue("immortal_screensaver").failCommits = true }
    val (status, body) = call("POST", "/backup/import", request)
    noRoomFor = null
    assertEquals(500, status)
    assertEquals("restore_incomplete", body.getString("error"))
  }

  /** The chores are restored first, then the list finds no room: everything before it is put back. */
  @Test fun aRestoreThatFailsHalfwayLeavesEverythingAsItWas() {
    seedPortal()
    seedPrefs(AlarmConfig.PREFS, mapOf("enabled" to true, "hour" to 6))
    choresFile.writeText(json(ChoreFixtures.state))
    val companion = File(dataDir, "no_backup/remote-companion.json").apply { parentFile!!.mkdirs(); writeText("{\"was\":1}") }
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")

    val fewer = ChoreFixtures.ok(ChoreOps.deleteChore(ChoreFixtures.state, "chbed", ChoreFixtures.LIVING))
    onDisk { ChoreStore.update(context, ChoreStore.Source.LOCAL) { fewer to Unit } }
    onDisk { HouseholdListStore.edit(context) { HouseholdListOps.add(it, "Bread", "Kitchen", 3_000L) } }
    val longer = list()
    companion.writeText("{\"is\":2}")
    prefs.getValue("immortal_screensaver").edit().putInt("dark_room_lux", 12).putString("extra", "x").commit()
    assertTrue(HouseholdKey.set(context, ByteArray(32) { 0x11 }))
    AlarmLedgerStore.edit(context) { it.turnedOff(MoreAlarms.MAIN_ID) }

    noRoomFor = "household_list.json"
    val request = importBody(backup)
    val told = ArrayList<ChoreState>()
    ChoreStore.setListener { _, _, after, _ -> told += after }
    val (status, body) = call("POST", "/backup/import", request)
    noRoomFor = null
    assertEquals(500, status)
    assertEquals("backup_failed", body.getString("error"))
    assertEquals("The chores were restored and put back", listOf(ChoreFixtures.state, fewer), told)

    val screensaver = prefs.getValue("immortal_screensaver")
    assertEquals(12, screensaver.getInt("dark_room_lux", 0))
    assertEquals("x", screensaver.getString("extra", null))
    assertEquals("11".repeat(32), HouseholdKey.get(context)?.let(HouseholdKey::toHex))
    assertFalse("Turned off since", AlarmConfig.load(context).enabled)
    assertEquals("{\"is\":2}", companion.readText())
    assertEquals(fewer, chores())
    assertEquals(longer, list())
    assertEquals(longer, savedList())
    StoresOnDisk.saved()
    assertEquals(fewer, ChoreCodec.decodeState(JSONObject(choresFile.readText())))
  }

  /** No import has both today; the order must hold all the same. */
  @Test fun whenTheHouseholdSettingsFailNoOtherPortalHearsOfTheRestore() {
    seedPortal()
    onDisk { HouseholdListStore.edit(context) { HouseholdListOps.remove(it, MILK.items.keys.single(), "Living", 2_000L) } }
    val deleted = list()
    val told = ArrayList<HouseholdListState>()
    HouseholdListStore.setListener { _, _, after, _ -> told += after }
    val plan = FleetBackupArchive.Plan(mapOf(ReminderAlerts.PREFS to emptyMap<String, FleetBackupArchive.PrefValue>()),
        mapOf("files/household_list.json" to json(MILK).toByteArray()), mapOf("screensaver.shuffle" to false), emptyList())
    householdFails = true
    assertTrue(onDisk { runCatching { routes.write(plan, routes.storesOf(plan.files, 1_000L, "Kitchen")) } }.isFailure)
    assertEquals(emptyList<HouseholdListState>(), told)
    assertEquals(deleted, list())
    assertEquals("Reminders still due may ring", 0, announcementsRestored)
    onDisk { routes.write(plan, routes.storesOf(plan.files, 1_000L, "Kitchen")) }
    assertEquals(1, told.single().live().size)
    assertEquals(1, announcementsRestored)
  }

  @Test fun aBackupMadeWhileTheAlarmsCouldNotBeReadErasesNone() {
    seedPortal()
    val alarms = listOf(AlarmConfig.PREFS, MoreAlarms.PREFS, SunriseConfig.PREFS)
    (alarms + "immortal_other").forEach { seedPrefs(it, emptyMap()) }
    enrolAndConfirm()
    val (body, _) = exportAndOpen()
    (alarms + "immortal_other").forEach { seedPrefs(it, mapOf("enabled" to true)) }
    assertEquals(200, call("POST", "/backup/import", importBody(body.getJSONObject("backup"))).first)
    alarms.forEach { assertTrue(it, prefs.getValue(it).contains("enabled")) }
    assertFalse("any other file is restored as it was", prefs.getValue("immortal_other").contains("enabled"))
  }

  @Test fun anAlarmAndALightRestoredAsOnAreNoLongerKeptOff() {
    seedPortal()
    for (name in listOf(AlarmConfig.PREFS, SunriseConfig.PREFS)) seedPrefs(name, mapOf("enabled" to true, "hour" to 6))
    val other = MoreAlarms.Alarm(3, AlarmConfig.Config(true, 9, 0, "Tea", setOf(7)))
    seedPrefs(MoreAlarms.PREFS, mapOf(MoreAlarms.KEY to MoreAlarms.encode(listOf(other))))
    enrolAndConfirm()
    val (body, _) = exportAndOpen()
    AlarmLedgerStore.edit(context) { it.turnedOff(MoreAlarms.MAIN_ID).turnedOff(WakeLightState.LEDGER_ID).turnedOff(3) }
    assertFalse(MoreAlarms.load(context).single().config.enabled)
    assertFalse(AlarmConfig.load(context).enabled || SunriseConfig.load(context).enabled)
    assertEquals(200, call("POST", "/backup/import", importBody(body.getJSONObject("backup"))).first)
    assertTrue(AlarmConfig.load(context).enabled && SunriseConfig.load(context).enabled)
    assertEquals(listOf(other), MoreAlarms.load(context))
  }

  @Test fun theExportCarriesTheHouseholdKeyWhereverItIsStored() {
    seedPortal()
    // Sealed in the Keystore, the key is no longer a prefs file the export would list on its own.
    File(dataDir, "shared_prefs/immortal_household.xml").delete()
    enrolAndConfirm()
    val (_, plain) = exportAndOpen()
    val archive = FleetBackupArchive.decode(plain, platform::householdWellFormed)
    assertEquals(mapOf("k" to FleetBackupArchive.PrefValue.Str("ab".repeat(32))),
        archive.prefs.getValue("immortal_household"))
  }

  @Test fun sameDeviceImportBringsTheHouseholdKeyBack() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    assertTrue(HouseholdKey.set(context, ByteArray(32) { 0x11 }))
    val (status, body) = call("POST", "/backup/import", importBody(backup))
    assertEquals(body.toString(), 200, status)
    assertEquals("ab".repeat(32), HouseholdKey.get(context)?.let(HouseholdKey::toHex))
  }

  @Test fun anotherDevicesArchiveIsRefusedWithoutCrossDevice() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    androidId = "ffffffffffffffff"
    prefs.getValue("immortal_screensaver").edit().putInt("dark_room_lux", 12).commit()
    val (status, body) = call("POST", "/backup/import", importBody(backup))
    assertEquals(409, status)
    assertEquals("different_device", body.getString("error"))
    assertEquals(12, prefs.getValue("immortal_screensaver").getInt("dark_room_lux", 0))
  }

  @Test fun theSameSerialConfirmationRestoresAfterAnIdentityChangeButNotWithCrossDevice() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    androidId = "ffffffffffffffff" // reinstalled with another signing key
    prefs.getValue("immortal_screensaver").edit().putInt("dark_room_lux", 12).commit()
    val both = importBody(backup, crossDevice = true).put("sameSerial", true)
    assertEquals("bad_scope", call("POST", "/backup/import", both).second.getString("error"))
    val (status, body) = call("POST", "/backup/import", importBody(backup).put("sameSerial", true))
    assertEquals(body.toString(), 200, status)
    assertFalse(body.getBoolean("sameDevice"))
    assertEquals(7, prefs.getValue("immortal_screensaver").getInt("dark_room_lux", 0))
  }

  @Test fun crossDeviceAppliesOnlyHouseholdSettings() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    androidId = "ffffffffffffffff"
    prefs.getValue("immortal_household").edit().putString("k", "cd".repeat(32)).commit()
    prefs.getValue("remote_pairing").edit().putStringSet("sessions", mutableSetOf("new-phone")).commit()
    val (status, body) = call("POST", "/backup/import", importBody(backup, crossDevice = true))
    assertEquals(body.toString(), 200, status)
    assertEquals(listOf(mapOf<String, Any>("screensaver.shuffle" to true)), appliedHousehold)
    assertEquals("cd".repeat(32), prefs.getValue("immortal_household").getString("k", null))
    assertEquals(setOf("new-phone"), prefs.getValue("remote_pairing").getStringSet("sessions", null))
  }

  @Test fun aDryRunWritesNothing() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    prefs.getValue("immortal_screensaver").edit().putInt("dark_room_lux", 12).commit()
    val (status, body) = call("POST", "/backup/import", importBody(backup, dryRun = true))
    assertEquals(200, status)
    assertTrue(body.getBoolean("dryRun"))
    assertEquals(3, body.getJSONObject("plan").getInt("prefFiles"))
    assertEquals(12, prefs.getValue("immortal_screensaver").getInt("dark_room_lux", 0))
  }

  @Test fun anImportSessionIsSingleUseAndExpires() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    val request = importBody(backup, dryRun = true)
    assertEquals(200, call("POST", "/backup/import", request).first)
    assertEquals("import_session_unknown", call("POST", "/backup/import", request).second.getString("error"))
    val late = importBody(backup, dryRun = true)
    now += FleetBackupRoutes.SESSION_MS
    assertEquals("import_session_expired", call("POST", "/backup/import", late).second.getString("error"))
  }

  @Test fun theOriginalWrappedKeyCannotBeImported() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    val request = importBody(backup).put("backup", backup) // not re-wrapped to the one-time key
    val (status, body) = call("POST", "/backup/import", request)
    assertEquals(422, status)
    assertEquals("wrong_key", body.getString("error"))
  }

  @Test fun aTamperedArchiveIsRefusedBeforeAnyWrite() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    prefs.getValue("immortal_screensaver").edit().putInt("dark_room_lux", 12).commit()
    val request = importBody(backup)
    val sealed = request.getJSONObject("backup")
    val ciphertext = Base64.getDecoder().decode(sealed.getString("ciphertext")).also { it[0] = (it[0].toInt() xor 1).toByte() }
    sealed.put("ciphertext", b64(ciphertext))
    val (status, body) = call("POST", "/backup/import", request)
    assertEquals(422, status)
    assertEquals("seal_broken", body.getString("error"))
    assertEquals(12, prefs.getValue("immortal_screensaver").getInt("dark_room_lux", 0))
  }

  @Test fun anImportsApplyMayFollowItsBeginAtOnceButBeginsAreLimited() {
    seedPortal()
    enrolAndConfirm()
    val backup = call("POST", "/backup/export").second.getJSONObject("backup")
    val request = importBody(backup, dryRun = true) // its begin runs now
    assertEquals(200, call("POST", "/backup/import", request, advanceMs = 0).first)
    val (status, body) = call("POST", "/backup/import", JSONObject().put("op", "begin"), advanceMs = 0)
    assertEquals(429, status)
    assertEquals("backup_rate_limited", body.getString("error"))
    assertEquals(200, call("POST", "/backup/import", JSONObject().put("op", "begin")).first)
  }

  @Test fun methodsAreCheckedAndCallsAreRateLimited() {
    assertEquals(405, call("GET", "/backup/export").first)
    assertEquals(405, call("GET", "/backup/import").first)
    val req = { FleetHttpServer.Request("GET", "/backup/key", "", emptyMap(), ByteArrayInputStream(ByteArray(0)), 0) }
    assertEquals(200, routes.handle(req()).status)
    val limited = routes.handle(req())
    assertEquals(429, limited.status)
    assertEquals("2", limited.extraHeaders["Retry-After"])
  }

  @Test fun exportFailsClosedWithoutADeviceIdentity() {
    seedPortal()
    enrolAndConfirm()
    androidId = null
    assertEquals("device_identity_unavailable", call("POST", "/backup/export").second.getString("error"))
  }

  private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

  companion object {
    private val MILK: HouseholdListState = HouseholdListOps.add(HouseholdListState(), "Milk", "Kitchen", 1_000L).state
    private val MAC: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair()
    private val OTHER: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair()
  }
}
