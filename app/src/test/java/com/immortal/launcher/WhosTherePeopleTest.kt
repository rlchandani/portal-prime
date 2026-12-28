/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import com.immortal.launcher.youtube.YtSecureStore
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito

/** The page and the disk tell the same story, also when the disk fails. */
class WhosTherePeopleTest {
  @get:Rule val folder = TemporaryFolder()

  /** Encrypted under a key, like the real one: without it the file is there but can't be read. */
  private class Disk : YtSecureStore {
    var file: String? = null
    var key = true
    var stuck = false
    override fun load(): String? = file?.also { if (!key) throw IOException("key gone") }
    override fun save(text: String) { if (stuck) throw IOException("disk"); key = true; file = text }
    override fun clear() { if (stuck) throw IOException("disk"); file = null }
    fun names() = load()?.let(WhosThereCodec::decode)?.people.orEmpty().map { it.name }
  }

  private val disk = Disk()
  private val unreadable by lazy { File(folder.root, "unreadable") }
  private val files by lazy { WhosThereFaceFiles(disk, unreadable) { disk.key = false } }
  private val queued = ArrayDeque<Runnable>()
  private val people = WhosTherePeople(Executor { queued += it })
  private val page get() = people.state.value.people.map { it.name }
  private val results = mutableListOf<Boolean>()

  private fun runDisk() = Mockito.mockStatic(Log::class.java).use { while (queued.isNotEmpty()) queued.removeFirst().run() }
  private fun person(id: String, name: String) = WhosTherePerson(id, name, WhosThereRole.entries.first(), 0, 1L)
  private fun setUp(vararg names: String) {
    names.forEach { n -> people.update(files, { it.upsert(person(id(n), n)) }) {} }
    runDisk()
    assertEquals(names.toList(), disk.names())
  }
  private fun id(name: String) = "person$name".lowercase()
  private fun delete(name: String) = people.delete(files, id(name)) { results += it }

  @Test fun aDeletedPersonLeavesThePageOnceTheyAreOffTheDisk() {
    setUp("A", "B")
    delete("A")
    assertEquals("not before", listOf("A", "B"), page)
    runDisk()
    assertEquals(listOf("B"), page); assertEquals(listOf("B"), disk.names())
    assertEquals(listOf(true), results)
  }

  @Test fun aFailedDeleteKeepsThemOnBoth() {
    setUp("A", "B")
    disk.stuck = true; delete("A"); runDisk()
    assertEquals(listOf(false), results)
    assertEquals(listOf("A", "B"), page); assertEquals(listOf("A", "B"), disk.names())
  }

  @Test fun theLastPersonTakesTheFilesAndTheKeyAlong() {
    setUp("A"); unreadable.writeText("old")
    delete("A"); runDisk()
    assertEquals(listOf(true), results)
    assertTrue(page.isEmpty() && disk.file == null && !unreadable.exists() && !disk.key)
  }

  @Test fun deletingOnePersonAlsoRemovesAnOlderFileThatMayHoldThem() {
    setUp("A", "B"); unreadable.writeText("old")
    delete("A"); runDisk()
    assertEquals(listOf(true), results)
    assertFalse(unreadable.exists())
    assertEquals(listOf("B"), page); assertEquals(listOf("B"), disk.names())
    assertTrue("the others still need the key", disk.key)
  }

  @Test fun anOlderFileThatStaysMeansThePersonWasNotDeleted() {
    setUp("A", "B")
    unreadable.mkdir(); File(unreadable, "x").writeText("can't be deleted")
    delete("A"); runDisk()
    assertEquals(listOf(false), results)
    assertEquals(listOf("A", "B"), page); assertEquals(listOf("A", "B"), disk.names())
  }

  @Test fun addingSomebodyLeavesTheOlderFileAlone() {
    unreadable.writeText("old")
    setUp("A")
    assertTrue(unreadable.exists())
  }

  @Test fun aFailedDeleteOfTheLastPersonKeepsThemReadable() {
    setUp("A")
    disk.stuck = true; delete("A"); runDisk()
    assertEquals(listOf(false), results)
    assertEquals(listOf("A"), page)
    assertEquals("the key is still there", listOf("A"), disk.names())
    disk.stuck = false; delete("A"); runDisk()
    assertEquals(listOf(false, true), results)
    assertTrue(page.isEmpty())
  }

  @Test fun anUpdateMadeMeanwhileDoesNotBringADeletedPersonBack() {
    setUp("A", "B")
    delete("A"); people.update(files, { it.upsert(person(id("C"), "C")) }) { results += it }
    runDisk()
    assertEquals(listOf(true, true), results)
    assertEquals(listOf("B", "C"), page); assertEquals(listOf("B", "C"), disk.names())
  }

  @Test fun anUpdateThatCouldNotBeStoredSaysSo() {
    setUp("A")
    disk.stuck = true
    people.update(files, { it.upsert(person(id("B"), "B")) }) { results += it }
    runDisk()
    assertEquals(listOf(false), results); assertEquals(listOf("A"), disk.names())
  }

  @Test fun aFileThatCouldNotBeReadAtTheStartIsNotWrittenOver() {
    setUp("A", "B")
    people.loaded(WhosThereHousehold()) // a new start, with the Keystore away
    people.unread { runCatching { disk.load() }.getOrNull()?.let(WhosThereCodec::decode) }
    disk.key = false
    people.update(files, { it.upsert(person(id("C"), "C")) }) { results += it }
    runDisk()
    assertEquals("not stored", listOf(false), results)
    assertEquals("still set up meanwhile", listOf("C"), page)
    disk.key = true
    assertEquals(listOf("A", "B"), disk.names())
    people.update(files, { it }) { results += it }
    runDisk()
    assertEquals(listOf(false, true), results)
    assertEquals(listOf("A", "B", "C"), page); assertEquals(listOf("A", "B", "C"), disk.names())
  }

  @Test fun aLoadStillQueuedDoesNotBringFacesBackAfterDeletingEverything() {
    setUp("A")
    val saved = people.state.value
    queued += Runnable { people.loaded(saved) }
    people.deleteAll { results += files.wipe() }
    assertTrue("at once", page.isEmpty())
    runDisk()
    assertTrue(page.isEmpty())
    people.update(files, { it.upsert(person(id("B"), "B")) }) {}
    runDisk()
    assertEquals(listOf("B"), page); assertEquals(listOf("B"), disk.names())
    assertEquals(listOf(true), results)
  }

  @Test fun deletingEverythingDestroysTheKeyEvenWhenAFileStays() {
    setUp("A")
    disk.stuck = true
    assertFalse(runCatching { files.wipe() }.getOrDefault(false))
    assertFalse(disk.key)
    assertTrue(runCatching { disk.load() }.isFailure)
  }
}
