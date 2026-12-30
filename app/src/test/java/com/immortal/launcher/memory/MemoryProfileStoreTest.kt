/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.memory

import com.immortal.launcher.FleetSecretPaths
import com.immortal.launcher.youtube.YtSecureStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MemoryProfileStore] over a stand-in for the Keystore file store: one sealed file per scope,
 * nothing readable at rest, and no failure throws: what is lost reads as empty, what is out of reach as null.
 */
class MemoryProfileStoreTest {
  private val root = File(Files.createTempDirectory("app").toFile(), "no_backup").apply { mkdirs() }
  private val dir = File(root, MemoryProfileStore.DIR)
  private val logged = mutableListOf<String>()
  private var broken = false
  private val store = MemoryProfileStore(dir, { SealingFake(it) }, logged::add)

  private val person = MemoryScope.Person("p1")
  private val warriors = MemoryFact("team:nba.gsw", MemoryFact.Kind.TEAM, "Golden State Warriors",
      evidence = listOf(Evidence(Evidence.Source.UTTERANCE, 2L, "family", "c1", 0.3)),
      confidence = 0.6, state = MemoryFact.State.ACTIVE, firstSeenMs = 1L, lastSeenMs = 2L)

  @Test fun aSavedProfileLoadsBackPerScope() {
    assertTrue(store.save(MemoryProfile(person, listOf(warriors))))
    assertTrue(store.save(MemoryProfile(MemoryScope.Household)))

    assertEquals(listOf(warriors), store.load(person)!!.facts)
    assertTrue(store.load(MemoryScope.Household)!!.facts.isEmpty())
    assertEquals(listOf(MemoryScope.Household, person), store.scopes())
    assertTrue(File(dir, "person-p1.bin").isFile && File(dir, "household.bin").isFile)
  }

  @Test fun nothingReadableIsWrittenToDisk() {
    store.save(MemoryProfile(person, listOf(warriors)))
    val bytes = dir.walkTopDown().filter { it.isFile }.joinToString { it.readText(Charsets.ISO_8859_1) }
    assertFalse(bytes.contains("Warriors"))
    assertFalse(bytes.contains("team:nba"))
  }

  @Test fun aMissingProfileIsEmpty() {
    assertEquals(MemoryProfile(person), store.load(person))
  }

  @Test fun aFileOutOfReachIsNotAnEmptyOneAndIsKept() {
    store.save(MemoryProfile(person, listOf(warriors)))
    broken = true

    assertNull(store.load(person))
    assertTrue(File(dir, "person-p1.bin").isFile)

    broken = false
    assertEquals(listOf(warriors), store.load(person)!!.facts)
  }

  @Test fun aFileWhoseKeyIsLostStartsEmpty() {
    val lost = object : YtSecureStore {
      override fun load(): String? = throw com.immortal.launcher.SealingKeyLostException()
      override fun save(text: String) = Unit
      override fun clear() = Unit
    }
    assertEquals(MemoryProfile(person), MemoryProfileStore(dir, { lost }, logged::add).load(person))
  }

  @Test fun anotherScopesFileLoadsEmpty() {
    store.save(MemoryProfile(person, listOf(warriors)))
    File(dir, "person-p1.bin").copyTo(File(dir, "person-p2.bin"))
    assertTrue(store.load(MemoryScope.Person("p2"))!!.facts.isEmpty())
  }

  @Test fun aFailedSaveReportsFalseAndKeepsTheOldProfile() {
    store.save(MemoryProfile(person, listOf(warriors)))
    broken = true
    assertFalse(store.save(MemoryProfile(person)))
    broken = false
    assertEquals(listOf(warriors), store.load(person)!!.facts)
  }

  @Test fun forgetRemovesOneScopeAndForgetAllRemovesEverything() {
    store.save(MemoryProfile(person, listOf(warriors)))
    store.save(MemoryProfile(MemoryScope.Household))

    assertTrue(store.forget(person))
    assertEquals(listOf<MemoryScope>(MemoryScope.Household), store.scopes())

    File(dir, "stray.tmp").writeText("x")
    assertTrue(store.forgetAll())
    assertTrue(store.scopes().isEmpty())
    assertTrue(dir.listFiles().isNullOrEmpty())
  }

  private val toGo = MemoryRemovals(profiles = mapOf(person to 5L), facts = mapOf(MemoryScope.Household to mapOf("team:nba.gsw" to 6L)),
      usage = setOf(person), feedback = setOf(MemoryScope.Household), wiped = setOf("usage"))

  @Test fun whatIsToGoIsStoredWithoutTheKeystoreAndGoesWhenDone() {
    broken = true
    assertEquals(MemoryRemovals(), store.loadRemovals())
    assertTrue(store.saveRemovals(toGo))
    assertEquals(toGo, store.loadRemovals())
    val file = File(dir, MemoryProfileStore.REMOVALS)
    assertTrue(FleetSecretPaths.isBlocked(file))
    assertTrue(store.saveRemovals(MemoryRemovals()))
    assertTrue("Neither the list nor its copy", dir.listFiles().isNullOrEmpty())
  }

  @Test fun aDamagedListOfWhatIsToGoCostsNothing() {
    store.save(MemoryProfile(person, listOf(warriors)))
    File(dir, MemoryProfileStore.REMOVALS).writeText("{\"v\":1,\"profi")
    assertEquals(MemoryRemovals(), store.loadRemovals())
    assertEquals(listOf(warriors), store.load(person)!!.facts)
  }

  @Test fun aDamagedListOfWhatIsToGoIsMadeGoodByItsCopy() {
    val list = File(dir, MemoryProfileStore.REMOVALS)
    val copy = File(dir, MemoryProfileStore.REMOVALS_COPY)
    for (damage in listOf("", "not json", toGo.encode().dropLast(1), "{\"v\":2}")) {
      store.saveRemovals(toGo)
      list.writeText(damage)
      assertEquals(damage, toGo, store.loadRemovals())
    }
    val some = "{\"v\":1,\"profiles\":{\"${person.token}\":5},\"facts\":{\"house"
    list.writeText(some)
    copy.writeText("{\"v\":1,\"usage\":[\"${person.token}\"],\"feedb")
    assertEquals("Both damaged: what each still says",
        MemoryRemovals(profiles = mapOf(person to 5L), usage = setOf(person)), store.loadRemovals())

    list.delete()
    copy.writeText(toGo.encode())
    assertEquals("Done before the copy went: it doesn't count", MemoryRemovals(), store.loadRemovals())
  }

  @Test fun whatOnlyTheDamagedListSaysIsToGoCountsBesideAWholeCopy() {
    val late = MemoryScope.Person("p2")
    val list = File(dir, MemoryProfileStore.REMOVALS)
    store.saveRemovals(toGo)
    list.writeText("{\"v\":1,\"profiles\":{\"${late.token}\":9},\"facts\":{\"house")
    assertEquals(toGo.copy(profiles = mapOf(person to 5L, late to 9L)), store.loadRemovals())
    list.writeText("{\"v\":1,\"wiped\":[\"foryou\"],\"x")
    assertEquals("A file written since stays", setOf("usage", "foryou"), store.loadRemovals()!!.wiped)
  }

  @Test fun aListOfWhatIsToGoThatCannotBeReadIsNotAnEmptyOne() {
    File(dir, MemoryProfileStore.REMOVALS).mkdirs()
    assertNull(store.loadRemovals())
  }

  @Test fun forgetAllKeepsWhatIsNewerAndTheListOfWhatIsToGo() {
    store.save(MemoryProfile(person))
    store.save(MemoryProfile(MemoryScope.Household))
    store.saveRemovals(toGo)
    assertTrue(store.forgetAll(setOf("household")))
    assertEquals(listOf<MemoryScope>(MemoryScope.Household), store.scopes())
    assertEquals(toGo, store.loadRemovals())
  }

  @Test fun theStoreIsBlockedFromFleetFileRoutes() {
    store.save(MemoryProfile(person))
    assertTrue(FleetSecretPaths.isBlocked(File(dir, "person-p1.bin")))
    assertTrue(FleetSecretPaths.isBlocked(dir))
  }

  @Test fun logsNeverCarryProfileContent() {
    store.save(MemoryProfile(person, listOf(warriors)))
    broken = true
    store.load(person)
    store.save(MemoryProfile(person, listOf(warriors)))
    assertTrue(logged.isNotEmpty())
    assertTrue(logged.toString(), logged.none { it.contains("Warriors") || it.contains("nba") })
  }

  /** Stands in for YtKeystoreSecureStore: writes a reversible scramble, never the plaintext. */
  private inner class SealingFake(private val file: File) : YtSecureStore {
    override fun load(): String? {
      if (broken) throw IOException("keystore unavailable")
      if (!file.isFile) return null
      return String(file.readBytes().map { (it.toInt() xor MASK).toByte() }.toByteArray(), Charsets.UTF_8)
    }

    override fun save(text: String) {
      if (broken) throw IOException("keystore unavailable")
      file.parentFile?.mkdirs()
      file.writeBytes(text.toByteArray(Charsets.UTF_8).map { (it.toInt() xor MASK).toByte() }.toByteArray())
    }

    override fun clear() {
      file.delete()
    }
  }

  private companion object {
    const val MASK = 0x5a
  }
}
