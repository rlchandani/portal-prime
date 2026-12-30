/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.youtube.YtKeystoreSecureStore
import com.immortal.launcher.youtube.replaceWith
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A Keystore that fails for a moment must never cost a sealed file, and one that lost a key must not block for ever. */
class SealingKeysTest {
  @get:Rule val folder = TemporaryFolder()
  private val source = FakeKeySource()
  private val warnings = mutableListOf<String>()
  private val keys = source.sealingKeys { warnings += it }
  private val file by lazy { File(folder.root, "one.bin") }
  private val sibling by lazy { File(folder.root, "two.bin") }

  private fun store(f: File = file) = YtKeystoreSecureStore(f, ALIAS, { listOf(file, sibling) }, keys)
  private fun written(text: String = "good") = store().save(text).also { source.created.clear() }

  // --- opening -----------------------------------------------------------------------------------------

  @Test fun aFirstWriteMakesTheKeyAndReadsBack() {
    store().save("good")
    assertEquals("good", store().load())
    assertEquals(listOf(ALIAS), source.created)
    assertTrue(warnings.isEmpty())
  }

  @Test fun noFileReadsAsNothingWithoutAKey() {
    assertNull(store().load())
    assertTrue(source.created.isEmpty())
  }

  @Test fun aKeyMissingOnceIsLookedForAgain() {
    written()
    source.misses.set(1)
    assertEquals("good", store().load())
    assertTrue(source.created.isEmpty())
  }

  @Test fun openingNeverMakesAKey() {
    written()
    source.unreachable = true
    assertThrows(SealingKeyUnavailableException::class.java) { store().load() }
    assertTrue(store().readSealed() === SealedRead.Later)
    source.unreachable = false
    assertEquals("good", store().load())
    source.keys.clear()
    assertThrows(SealingKeyLostException::class.java) { store().load() }
    assertTrue(store().readSealed() === SealedRead.Gone)
    assertTrue(source.created.isEmpty())
  }

  @Test fun anExceptionIsNotALostKeyAndItsTextStaysOut() {
    written()
    source.failing = true
    val e = assertThrows(SealingKeyUnavailableException::class.java) { store().load() }
    assertFalse("secret detail" in e.message.orEmpty())
    assertNull(e.cause)
    source.failing = false
    assertEquals("good", store().load())
  }

  @Test fun anotherKeyOrADamagedFileIsGoneForGood() {
    written()
    source.create(ALIAS)
    assertTrue(store().readSealed() === SealedRead.Gone)
    file.writeBytes(byteArrayOf(9, 9, 9))
    assertTrue(store().readSealed() === SealedRead.Gone)
  }

  @Test fun aKeystoreThatIsAwayIsNotWaitedForOnEveryCall() {
    written()
    var now = 0L
    val store = YtKeystoreSecureStore(file, ALIAS, keys = source.sealingKeys(now = { now }))
    source.unreachable = true
    repeat(5) { assertThrows(SealingKeyUnavailableException::class.java) { store.load() } }
    assertEquals("waited for once", 3, source.pauses)
    source.unreachable = false
    assertEquals("but found as soon as it is back", "good", store.load())
    source.keys.clear()
    now += 10_000L
    assertThrows(SealingKeyLostException::class.java) { store.load() }
  }

  // --- remembering, with a clock that stands still ---------------------------------------------------------

  private fun still(mayWait: () -> Boolean = { true }) = source.sealingKeys(now = { 0L }, mayWait = mayWait)

  @Test fun aLostKeyIsWaitedForOnce() {
    written()
    source.keys.clear()
    val store = YtKeystoreSecureStore(file, ALIAS, keys = still())
    repeat(5) { assertThrows(SealingKeyLostException::class.java) { store.load() } }
    assertEquals(3, source.pauses)
    assertEquals(1, source.probes.get())
  }

  @Test fun aDamagedKeyFailsAtOnce() {
    written()
    source.failing = true
    val store = YtKeystoreSecureStore(file, ALIAS, keys = still())
    repeat(5) {
      assertThrows(SealingKeyUnavailableException::class.java) { store.load() }
      assertThrows(SealingKeyUnavailableException::class.java) { store.save("new") }
    }
    assertEquals(0, source.pauses)
    assertEquals(0, source.probes.get())
  }

  @Test fun whatIsRememberedIsAboutOneKeyOnly() {
    val keys = still()
    keys.toSeal("other") { false }
    assertThrows(SealingKeyLostException::class.java) { keys.toOpen(ALIAS) }
    source.misses.set(3)
    keys.toOpen("other")
  }

  @Test fun makingOrDeletingTheKeyClearsWhatIsRemembered() {
    val keys = still()
    assertThrows(SealingKeyLostException::class.java) { keys.toOpen(ALIAS) }
    keys.toSeal(ALIAS) { true }
    source.misses.set(1)
    keys.toOpen(ALIAS) // looked for again, not lost
    source.keys.clear()
    assertThrows(SealingKeyLostException::class.java) { keys.toOpen(ALIAS) }
    keys.forget(ALIAS)
    source.create(ALIAS)
    source.misses.set(1)
    keys.toOpen(ALIAS)
  }

  @Test fun oneEmptyAnswerAfterExceptionsIsNotALostKey() {
    written()
    source.failures.set(4)
    source.misses.set(1)
    assertThrows(SealingKeyUnavailableException::class.java) { YtKeystoreSecureStore(file, ALIAS, keys = still()).load() }
    source.failures.set(0)
    source.misses.set(0)
    assertEquals("good", store().load())
  }

  @Test fun theMainThreadNeverWaitsAndLearnsOfALossFromAnother() {
    written()
    source.keys.clear()
    var main = true
    val store = YtKeystoreSecureStore(file, ALIAS, keys = still(mayWait = { !main }))
    assertThrows(SealingKeyUnavailableException::class.java) { store.load() }
    assertThrows(SealingKeyUnavailableException::class.java) { store.save("new") }
    assertEquals(0, source.pauses)
    assertEquals(0, source.probes.get())
    main = false
    assertThrows(SealingKeyLostException::class.java) { store.load() }
    main = true
    assertThrows(SealingKeyLostException::class.java) { store.load() }
    assertEquals(3, source.pauses)
  }

  @Test fun theMainThreadDoesNotQueueBehindAWait() {
    val waiting = CountDownLatch(1)
    val go = CountDownLatch(1)
    val main = Thread.currentThread()
    val keys = SealingKeys(source, pause = { waiting.countDown(); go.await(10, TimeUnit.SECONDS) }, nowMs = { 0L },
        mayWait = { Thread.currentThread() !== main }, warn = {})
    val other = thread { runCatching { keys.toOpen(ALIAS) } }
    try {
      assertTrue(waiting.await(10, TimeUnit.SECONDS))
      assertThrows(SealingKeyUnavailableException::class.java) { keys.toOpen(ALIAS) }
      assertTrue("still waiting", other.isAlive)
    } finally {
      go.countDown()
      other.join(60_000)
    }
  }

  // --- deleting, and the list of the removed ---------------------------------------------------------------------

  @Test fun aFailedDeleteIsReported() {
    store().clear() // nothing there is fine
    file.mkdirs()
    File(file, "x").writeText("can't be deleted")
    assertThrows(IOException::class.java) { store().clear() }
  }

  @Test fun theListOfTheRemovedNeedsNoKeyAndLeavesNoFileBehind() {
    assertNull(store().loadRemoved())
    store().saveRemoved("list")
    assertEquals("list", store().loadRemoved())
    assertTrue(source.created.isEmpty())
    store().saveRemoved(null)
    assertTrue(folder.root.list().isNullOrEmpty())
  }

  // --- a power cut -------------------------------------------------------------------------------------

  @Test fun theNewFileIsWholeOnTheDiskBeforeItReplacesTheOldOne() {
    file.writeText("old")
    var flushed = 0
    file.replaceWith("newer".toByteArray()) { out ->
      flushed++
      out.fd.sync() // still open
      assertEquals("newer", File(folder.root, "one.bin.tmp").readText())
      assertEquals("old", file.readText())
    }
    assertEquals(1, flushed)
    assertEquals("newer", file.readText())
    assertEquals(listOf("one.bin"), folder.root.list()?.toList())
  }

  @Test fun aFailedFlushKeepsTheOldFileAndLeavesNoOther() {
    file.writeText("old")
    assertThrows(IOException::class.java) { file.replaceWith("newer".toByteArray()) { throw IOException("no space") } }
    assertEquals("old", file.readText())
    assertEquals(listOf("one.bin"), folder.root.list()?.toList())
  }

  // --- sealing -----------------------------------------------------------------------------------------

  @Test fun aShortFailureWhileWritingKeepsTheKeyAndTheFile() {
    written()
    source.misses.set(2)
    store().save("better")
    assertTrue(source.created.isEmpty())
    assertEquals("better", store().load())
  }

  @Test fun aWriteWhileTheKeystoreIsAwayFailsAndChangesNothing() {
    written()
    val before = file.readBytes()
    listOf<(Boolean) -> Unit>({ source.unreachable = it }, { source.failing = it }).forEach { broken ->
      broken(true)
      assertThrows(SealingKeyUnavailableException::class.java) { store().save("worse") }
      broken(false)
      assertArrayEquals(before, file.readBytes())
      assertEquals("good", store().load())
    }
    assertTrue(source.created.isEmpty())
  }

  @Test fun aSiblingsFileProtectsTheSharedKeyToo() {
    written()
    source.unreachable = true
    assertThrows(SealingKeyUnavailableException::class.java) { store(sibling).save("new") }
    source.unreachable = false
    source.misses.set(1)
    store(sibling).save("new")
    assertTrue(source.created.isEmpty())
    assertEquals("good", store().load())
    assertEquals("new", store(sibling).load())
  }

  @Test fun afterARealLossANewKeyIsMadeAndItIsSaid() {
    written()
    source.keys.clear()
    store().save("again")
    assertEquals("again", store().load())
    assertEquals(listOf(ALIAS), source.created)
    assertEquals(1, warnings.size)
    assertFalse("the probe is cleaned up", source.keys.containsKey(SealingKeys.PROBE))
  }

  @Test fun twoFirstWritesShareOneKey() {
    repeat(20) {
      source.keys.clear(); source.created.clear(); file.delete(); sibling.delete()
      val together = CyclicBarrier(2)
      val writers = listOf(file, sibling).map { f -> thread { together.await(10, TimeUnit.SECONDS); store(f).save(f.name) } }
      writers.forEach { it.join(10_000) }
      assertEquals(listOf(ALIAS), source.created)
      assertEquals("one.bin", store().load())
      assertEquals("two.bin", store(sibling).load())
    }
  }

  // --- the message key ----------------------------------------------------------------------------------

  private fun box() = CallMessageKeyBox(keys) { warnings += it }

  @Test fun theMessageKeySurvivesAKeystoreThatIsAway() {
    val key = box().forNew(folder.root)
    source.created.clear()
    source.unreachable = true
    assertThrows(SealingKeyUnavailableException::class.java) { box().open(folder.root) }
    assertThrows(SealingKeyUnavailableException::class.java) { box().forNew(folder.root) }
    source.unreachable = false
    assertArrayEquals(key, box().open(folder.root))
    assertArrayEquals(key, box().forNew(folder.root))
    assertTrue(source.created.isEmpty())
  }

  @Test fun aLostMessageKeyIsReplacedForNewMessagesOnly() {
    val old = box().forNew(folder.root)
    source.keys.clear()
    assertThrows(SealingKeyLostException::class.java) { box().open(folder.root) }
    val new = box().forNew(folder.root)
    assertFalse(old.contentEquals(new))
    assertArrayEquals(new, box().open(folder.root))
    assertTrue(warnings.isNotEmpty())
  }

  @Test fun forgettingTheMessageKeyDeletesBothParts() {
    val box = box()
    box.forNew(folder.root)
    box.forget(folder.root)
    assertTrue(source.keys.isEmpty())
    assertThrows(SealedFileDamagedException::class.java) { box.open(folder.root) }
  }

  private companion object {
    const val ALIAS = "fixture"
  }
}
