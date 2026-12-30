/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Saved downloads as one file each, the one-time move out of the old settings file, crashes and a full disk. */
class HttpCacheFilesTest {
  private val root: File = Files.createTempDirectory("http-cache-test").toFile()
  private val dir = File(root, "http_cache")
  private val warnings = mutableListOf<String>()
  private val nowMs = System.currentTimeMillis()

  @After fun clean() {
    root.deleteRecursively()
  }

  /** The old settings file. */
  private class Old(var entries: Map<String, HttpCacheEntry> = emptyMap(), var deletes: Boolean = true) : HttpCacheOldStore {
    var reads = 0
    override fun entries(): Map<String, HttpCacheEntry> { reads++; return entries }
    override fun delete(): Boolean {
      if (deletes) entries = emptyMap()
      return deletes
    }
  }

  /** The process dying: no `catch (e: Exception)` sees it. */
  private class Died : Error()

  /** A new instance is a new process: nothing is remembered but the disk. */
  private fun start(
      old: HttpCacheOldStore = Old(), maxEntry: Int = 1_000, maxTotal: Long = 10_000L, sync: (FileOutputStream) -> Unit = {},
  ) = HttpCacheFiles(dir, old, { warnings += it }, { nowMs }, maxEntry, maxTotal, sync)

  private fun saved() = dir.listFiles().orEmpty().filter { it.name.endsWith(".bin") }

  private fun oldStore(count: Int) = Old((1..count).associate { "k$it" to HttpCacheEntry("old$it", it.toLong()) })

  @Test fun aSavedDownloadIsThereAfterARestart() {
    assertTrue(start().put("news:a", "Zoë’s 日本 \uD83D\uDE00", 42L))
    assertEquals(HttpCacheEntry("Zoë’s 日本 \uD83D\uDE00", 42L), start().get("news:a"))
    assertEquals(42L, start().savedAt("news:a"))
    assertNull(start().get("news:b"))
    assertNull(start().savedAt("news:b"))
    assertEquals(emptyList<String>(), warnings)
  }

  @Test fun anEmptyTextAndAReplacementAreKept() {
    val files = start()
    files.put("a", "", 1L)
    assertEquals(HttpCacheEntry("", 1L), files.get("a"))
    files.put("a", "new", 2L)
    assertEquals(HttpCacheEntry("new", 2L), files.get("a"))
    assertEquals(1, saved().size)
  }

  @Test fun noAddressIsInAFileNameOrAWarning() {
    val key = "news_feed:https://example.org/private?token=abc"
    start(sync = { throw IOException("No space left: $key") }).put(key, "x", 1L)
    start().put(key, "x", 1L)
    val shown = warnings + dir.list().orEmpty()
    assertTrue(shown.isNotEmpty())
    assertTrue(shown.toString(), shown.none { "example" in it || "token" in it })
  }

  @Test fun aDamagedFileReadsAsNothingAndIsReplaced() {
    val files = start()
    files.put("a", "a long enough text", 5L)
    val file = saved().single()
    val whole = file.readBytes()
    listOf(whole.copyOf(whole.size - 3), whole.copyOf(4), ByteArray(0), ByteArray(whole.size), whole + 1.toByte()).forEach { bytes ->
      file.writeBytes(bytes)
      assertNull(files.get("a"))
      assertNull(files.savedAt("a"))
    }
    assertTrue(files.put("a", "again", 6L))
    assertEquals("again", files.get("a")?.value)
  }

  @Test fun aFullDiskKeepsTheOlderCopyWithItsOwnTime() {
    start().put("a", "older", 1L)
    val full = start(sync = { throw IOException("No space left on device") })
    assertFalse(full.put("a", "newer", 2L))
    assertEquals(HttpCacheEntry("older", 1L), full.get("a"))
    assertEquals("no half-written file stays", 1, saved().size + dir.list().orEmpty().count { it.endsWith(".tmp") })
  }

  @Test fun aCrashWhileSavingKeepsTheOlderCopy() {
    start().put("a", "older", 1L)
    diesIn { start(sync = { throw Died() }).put("a", "newer", 2L) }
    val next = start()
    assertEquals(HttpCacheEntry("older", 1L), next.get("a"))
    assertTrue("the leftover is cleared", dir.list().orEmpty().none { it.endsWith(".tmp") })
  }

  // ---- limits ----

  @Test fun aDownloadOverTheLimitIsNotSavedAndTheOlderOneStays() {
    val files = start(maxEntry = 10)
    files.put("a", "small", 1L)
    assertFalse(files.put("a", "x".repeat(11), 2L))
    assertEquals(HttpCacheEntry("small", 1L), files.get("a"))
    assertFalse("two bytes a letter count as two", files.put("b", "é".repeat(6), 2L))
  }

  @Test fun overTheTotalTheOldestGoesFirstNeverTheNewOne() {
    val files = start(maxTotal = 250L)
    listOf("a", "b").forEachIndexed { index, key ->
      val before = saved().toSet()
      files.put(key, "x".repeat(100), 1L)
      (saved().toSet() - before).single().setLastModified(nowMs - 10_000L + index * 2_000L)
    }
    files.put("c", "x".repeat(100), 1L)
    assertNull(files.get("a"))
    assertEquals(listOf(true, true), listOf("b", "c").map { files.get(it) != null })
  }

  @Test fun aDownloadNobodyRefreshedForAMonthGoesAtTheNextSave() {
    val files = start()
    files.put("removed feed", "x", 1L)
    saved().single().setLastModified(nowMs - HttpCacheFiles.MAX_AGE_MS - 60_000L)
    assertEquals("reading never removes: it may be all there is offline", "x", files.get("removed feed")?.value)
    files.put("a", "x", 1L)
    assertNull(files.get("removed feed"))
    assertEquals("x", files.get("a")?.value)
  }

  // ---- the one-time move ----

  @Test fun theOldDownloadsMoveOnceWithTheirTimes() {
    val old = oldStore(3)
    val first = start(old)
    assertEquals(listOf("old1", "old2", "old3"), (1..3).map { first.get("k$it")?.value })
    assertEquals(3L, first.savedAt("k3"))
    assertTrue("the old file is gone", old.entries.isEmpty())
    start(old).get("k1")
    assertEquals("not looked for again", 1, old.reads)
  }

  @Test fun nothingIsMovedBeforeTheFirstUse() {
    val old = oldStore(1)
    start(old)
    assertEquals(0, old.reads)
    assertFalse(dir.exists())
  }

  @Test fun aCrashAtAnyPointOfTheMoveLosesNothing() {
    for (diesAt in 1..3) {
      dir.deleteRecursively()
      val old = oldStore(3)
      var writes = 0
      diesIn { start(old, sync = { if (++writes == diesAt) throw Died() }).get("k1") }
      assertEquals("the old file stays until all are moved", 3, old.entries.size)
      val next = start(old)
      assertEquals("died at $diesAt", listOf("old1", "old2", "old3"), (1..3).map { next.get("k$it")?.value })
      assertTrue(old.entries.isEmpty())
    }
  }

  @Test fun aCrashAfterTheOldFileWentChangesNothing() {
    val old = oldStore(1)
    val dies = object : HttpCacheOldStore by old {
      override fun delete(): Boolean { old.delete(); throw Died() }
    }
    diesIn { start(dies).get("k1") }
    assertEquals("old1", start(old).get("k1")?.value)
  }

  @Test fun aFullDiskLeavesTheOldFileForTheNextStart() {
    val old = oldStore(3)
    var writes = 0
    val full = start(old, sync = { if (++writes == 2) throw IOException("No space left on device") })
    assertNull("asked for again from the network", full.get("k2"))
    assertEquals("old1", full.get("k1")?.value)
    assertEquals(3, old.entries.size)
    assertEquals("one try per start", 1, old.reads)
    assertEquals("old2", start(old).get("k2")?.value)
    assertTrue(old.entries.isEmpty())
  }

  @Test fun aSecondTryNeverReplacesANewerDownload() {
    val old = oldStore(2).apply { deletes = false }
    start(old).put("k1", "new", 99L)
    val next = start(old)
    assertEquals(HttpCacheEntry("new", 99L), next.get("k1"))
    assertEquals("old2", next.get("k2")?.value)
  }

  @Test fun anOldFileThatCannotBeReadIsNoCrash() {
    val broken = object : HttpCacheOldStore {
      override fun entries(): Map<String, HttpCacheEntry> = throw IllegalStateException("locked")
      override fun delete(): Boolean = throw AssertionError("never deleted unread")
    }
    val files = start(broken)
    assertNull(files.get("a"))
    assertTrue(files.put("a", "x", 1L))
    assertEquals("x", files.get("a")?.value)
  }

  @Test fun losingEveryFileOnlyMeansNothingIsSaved() {
    val files = start()
    files.put("a", "x", 1L)
    dir.deleteRecursively()
    assertNull(files.get("a"))
    assertTrue(files.put("a", "y", 2L))
    assertEquals("y", files.get("a")?.value)
  }

  @Test fun readersNeverSeeHalfADownload() {
    val files = start(maxEntry = 100_000, maxTotal = 1_000_000L)
    val texts = listOf("a".repeat(50_000), "b".repeat(20_000))
    files.put("k", texts[0], 1L)
    val writer = Thread { repeat(100) { files.put("k", texts[it % 2], 1L) } }.apply { start() }
    while (writer.isAlive) assertTrue(files.get("k")?.value in texts)
    writer.join()
  }

  private fun diesIn(work: () -> Unit) {
    try {
      work()
    } catch (expected: Died) {
      return
    }
    fail("the process should have died")
  }
}
