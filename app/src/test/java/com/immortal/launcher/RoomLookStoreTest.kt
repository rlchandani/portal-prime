/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.RoomLookFixtures.HOOK
import com.immortal.launcher.RoomLookFixtures.MemoryStore
import com.immortal.launcher.RoomLookFixtures.USER
import com.immortal.launcher.RoomLookFixtures.at
import com.immortal.launcher.RoomLookFixtures.mark
import com.immortal.launcher.RoomLookFixtures.pairing
import com.immortal.launcher.RoomLookFixtures.repository
import com.immortal.launcher.settings.SettingsDomains
import com.immortal.launcher.settings.SettingsSyncCatalog
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sealed store, and that nothing outside this Portal's own screens can read it or turn the feature on. */
class RoomLookStoreTest {
  private val oldTarget = checkNotNull(RoomLookTarget.of("https://old.example", OLD_HOOK))
  private val full = RoomLookState(pairing, listOf(at("09:00"), at("10:00")), owedCards = listOf(oldTarget))

  // --- codec and repository -----------------------------------------------------------------------

  @Test fun theStateSurvivesARoundTrip() {
    assertEquals(full, RoomLookCodec.decode(RoomLookCodec.encode(full)))
    assertEquals(RoomLookState(), RoomLookCodec.decode(RoomLookCodec.encode(RoomLookState())))
  }

  @Test fun anythingOddReadsAsNotPaired() {
    val good = RoomLookCodec.encode(full)
    listOf(null, "", "not json", "[]", "{}", good.replace("\"v\":1", "\"v\":2"), good.replace("https:", "http:"),
        good.replace(HOOK, "short"), good.replace(USER, "someone"), good.replace(mark, "x"),
        good.replace("https://old.example", "http://old.example"), good.replace(OLD_HOOK, "short"), good.replace("[[", "[7,["),
        """{"v":1,"cards":true,"asked":[]}""", """{"v":1,"asked":[]}""",
        """{"v":1,"cards":[],"asked":[],"pair":null}""", """{"v":1,"cards":[],"asked":[],"pair":"x"}""",
        """{"v":1,"cards":[],"asked":[${List(21) { "[1,1,1]" }.joinToString(",")}]}""",
    ).forEach { assertEquals(it, RoomLookState(), RoomLookCodec.decode(it)) }
  }

  @Test fun owedCardsAreKeptPerTargetAndNeverPastTheCap() {
    val store = MemoryStore()
    val repo = repository(store)
    val targets = (1..RoomLookRepository.MAX_OWED).map { checkNotNull(RoomLookTarget.of("https://ha$it.example", HOOK)) }
    targets.forEach { assertTrue(repo.oweCard(it)) }
    assertFalse(repo.oweCard(oldTarget))
    assertTrue(repo.cardSettled(targets[1]))
    assertEquals(targets - targets[1], repository(store).state.owedCards)
  }

  @Test fun aBrokenStoreIsOffAndAFailedWriteChangesNothing() {
    val store = MemoryStore(RoomLookCodec.encode(full))
    assertEquals(full, repository(store).state)
    val repo = repository(store)
    store.broken = true
    assertFalse(repo.update { it.copy(pairing = null) })
    assertEquals(full, repo.state)
    assertEquals(RoomLookState(), repository(store).state)
  }

  @Test fun aFailedReadIsNotAnEmptyStoreAndNothingOverwritesTheFile() {
    val store = MemoryStore(RoomLookCodec.encode(full), unreadable = true)
    val before = store.text
    val warnings = mutableListOf<String>()
    val repo = RoomLookRepository(store) { warnings += it }
    assertFalse(repo.readable)
    assertFalse(repo.update { it.copy(asked = listOf(at("11:00"))) })
    assertFalse(repo.oweCard(oldTarget))
    assertEquals(before, store.text)
    assertEquals("said once", 1, warnings.size)
    store.unreadable = false
    assertEquals("read again by itself", full, repo.state)
    assertTrue(repo.readable)
    assertTrue(repo.cardSettled(oldTarget))
    assertEquals(full.copy(owedCards = emptyList()), repository(store).state)
  }

  @Test fun anUnreadableStoreRefusesEverythingUntilItReads() {
    val store = MemoryStore(RoomLookCodec.encode(full), unreadable = true)
    val before = store.text
    val gate = RoomLookGate(repository(store))
    val noon = at("12:00")
    fun allow() = gate.allow(RoomLookTime.ONE_HOUR, noon, RoomLookFixtures.person, RoomLookFixtures.fine)
    assertEquals(RoomLookRefusal.UNREADABLE, gate.pair(pairing, RoomLookFixtures.person))
    assertEquals(RoomLookRefusal.UNREADABLE, allow())
    assertEquals(RoomLookStart.Refused(RoomLookRefusal.UNREADABLE), gate.begin(noon, RoomLookFixtures.fine))
    assertEquals(before, store.text)
    store.unreadable = false
    assertNull("still paired", allow())
  }

  @Test fun onlyForgettingThrowsAnUnreadableFileAway() {
    val store = MemoryStore(RoomLookCodec.encode(full), unreadable = true)
    val gate = RoomLookGate(repository(store))
    assertEquals("a card may have been owed", RoomLookForgotten.CARD_FAILED, gate.forget { })
    assertNull(store.text)
    assertNull("can be paired again", gate.pair(pairing, RoomLookFixtures.person))
    val stuck = MemoryStore(RoomLookCodec.encode(full), broken = true)
    assertEquals(RoomLookForgotten.NOT_ERASED, RoomLookGate(repository(stuck)).forget { })
    assertNotNull(stuck.text)
  }

  // --- the address and the secrets ----------------------------------------------------------------

  @Test fun onlyAPlainHttpsAddressIsATarget() {
    listOf("http://ha.example", "ha.example", "", "ftp://ha.example", "https://me:pw@ha.example", "https://ha.example/?a=1",
        "https://ha.example/#x").forEach { assertNull(it, RoomLookTarget.of(it, HOOK)) }
    listOf("", "short", "$HOOK/../../x", "a".repeat(129)).forEach { assertNull(it, RoomLookTarget.of("https://ha.example", it)) }
    assertEquals("https://ha.example/api/webhook/$HOOK", RoomLookTarget.of("https://ha.example", HOOK)?.url().toString())
    assertEquals("https://ha.example:8123/ha/api/webhook/$HOOK",
        RoomLookTarget.of("https://ha.example:8123/ha/", HOOK)?.url().toString())
  }

  @Test fun aNewWebhookIdIsLongAndNeverTheSame() {
    val a = RoomLookTarget.newWebhookId()
    assertEquals(64, a.length)
    assertNotEquals(a, RoomLookTarget.newWebhookId())
    assertNotNull(RoomLookTarget.of("https://ha.example", a))
  }

  @Test fun printingTheStateShowsNoSecret() {
    val text = "$full ${full.pairing} ${full.pairing?.target}"
    listOf(HOOK, OLD_HOOK, USER, mark, "ha.example", "old.example").forEach { assertFalse(it, it in text) }
  }

  // --- who can't reach it -------------------------------------------------------------------------

  private val sources = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
      .first { it.isDirectory }

  private fun kotlin(): List<File> = sources.walkTopDown().filter { it.extension == "kt" }.toList()

  /** Where the feature is named at all. A later stage adds its own screens here, never a network route. */
  private val mayMention = setOf("FleetSecretPaths.kt")

  @Test fun nothingElseInTheAppReachesIt() {
    val named = Regex("RoomLook|room_look|room\\.look")
    val found = kotlin().filter { !it.name.startsWith("RoomLook") && named.containsMatchIn(it.readText()) }.map { it.name }.toSet()
    assertEquals(mayMention, found)
  }

  @Test fun noRemoteSurfaceNamesIt() {
    // Stays true when the screens arrive: fleet, phone remote, MQTT, sync and backup never get a way in.
    val outside = Regex("^(Fleet|Remote|Mqtt|SettingsSync|HaShare|CcRemote|Notify|HomeRoutines|Hearthpane).*")
    val found = kotlin().filter { outside.matches(it.name) || it.parentFile.name == "settings" }
        .filter { it.name !in mayMention && "RoomLook" in it.readText() }.map { it.name }
    assertTrue("$found", found.isEmpty())
  }

  @Test fun noManifestComponentAndNoSetting() {
    val manifest = File(sources, "../../../../AndroidManifest.xml").canonicalFile.readText()
    assertFalse("RoomLook" in manifest)
    val keys = (SettingsDomains.all + SettingsDomains.syncOnly).flatMap { d -> d.specs.map { "${d.id}.${it.key}" } } +
        SettingsSyncCatalog.household.keys
    val named = keys.filter { Regex("room_?(look|picture)", RegexOption.IGNORE_CASE).containsMatchIn(it) }
    assertTrue("$named", named.isEmpty())
  }

  @Test fun fleetFileRoutesRefuseTheStore() {
    val root = File(Files.createTempDirectory("app").toFile(), "no_backup")
    val dir = File(root, RoomLookRepository.DIR).apply { mkdirs() }
    assertTrue(FleetSecretPaths.isBlocked(dir))
    assertTrue(FleetSecretPaths.isBlocked(File(dir, "look.bin")))
    assertTrue(FleetSecretPaths.isBlocked(File(root, "other/../${RoomLookRepository.DIR}/look.bin.tmp")))
    assertTrue(FleetSecretPaths.isPrivate(File(dir, "look.bin")))
  }

  @Test fun noBackupCarriesIt() {
    assertTrue(FleetBackupArchive.DATA_FILES.none { RoomLookRepository.DIR in it })
    val store = File(sources, "RoomLookStore.kt").readText()
    assertTrue("Android leaves no_backup out of its own backups", "noBackupFilesDir" in store)
    val mine = kotlin().filter { it.name.startsWith("RoomLook") }.joinToString("\n") { it.readText() }
    assertFalse("preferences are exported and synced", "getSharedPreferences" in mine)
    assertFalse(Regex("\\bSettingSpec\\b|\\bBoolSpec\\b|MqttPublisher|ServerSocket").containsMatchIn(mine))
  }

  @Test fun aPermissionIsNeverWrittenDown() {
    val gate = RoomLookGate(repository())
    val store = MemoryStore()
    val saved = RoomLookGate(repository(store))
    assertNull(saved.pair(pairing, RoomLookFixtures.person))
    val before = store.text
    assertNull(saved.allow(RoomLookTime.ONE_HOUR, at("12:00"), RoomLookFixtures.person, RoomLookFixtures.fine))
    assertEquals(before, store.text)
    assertNull(gate.allowedUntil(at("12:00"), RoomLookFixtures.nights, RoomLookFixtures.zone))
  }

  private companion object {
    const val OLD_HOOK = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
  }
}
