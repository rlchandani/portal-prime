/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.util.Log
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.MockedStatic
import org.mockito.Mockito

/** A damaged index never deletes a sealed message; only its age does. */
class SealedIndexTest {
  @get:Rule val folder = TemporaryFolder()
  private lateinit var log: MockedStatic<Log>
  private val now = System.currentTimeMillis()
  private val day = 24 * 60 * 60_000L

  @Before fun quietLog() { log = Mockito.mockStatic(Log::class.java) }
  @After fun restoreLog() = log.close()

  private fun message(n: Int) = CallMessage("%016x".format(n), "11111111-1111-1111-1111-111111111111", "Kitchen", now - n, 5_000, 4)
  private fun sealed(dir: File, id: String, suffix: String = ".hpv", ageMs: Long = 60_000L) =
      File(dir, id + suffix).apply { writeText("seal"); setLastModified(now - ageMs) }

  private fun start(dir: File) = SealedIndex(".hpv", CallMessageLimits.KEEP_MS, "Test").let { index ->
    index to index.load(dir, { File(dir, "index.json").readText() }, CallMessageList::read)
  }
  private fun names(rows: List<CallMessage>) = rows.map { it.id + ".hpv" }.toSet()

  @Test fun `with an unreadable index every message file stays`() {
    for (damage in listOf("", "not json", "[{", null)) {
      val dir = folder.newFolder()
      val file = sealed(dir, message(1).id)
      damage?.let { File(dir, "index.json").writeText(it) }
      val (index, rows) = start(dir)
      assertTrue("Nothing false is shown", rows.isEmpty())
      index.sweep(dir, emptySet(), now)
      assertTrue("$damage", file.exists())
      assertEquals(damage.orEmpty(), File(dir, "index.json.unreadable").readText())

      // The new index is sound and doesn't name the file: it is still not deleted, in this process or a later one.
      assertTrue(index.mayWrite(dir))
      File(dir, "index.json").writeText("[]")
      val (later, _) = start(dir)
      later.sweep(dir, emptySet(), now + day)
      assertTrue(file.exists())
      later.sweep(dir, emptySet(), now + 31 * day)
      assertEquals("After thirty days all of it is gone", listOf("index.json"), dir.list()!!.toList())
    }
  }

  @Test fun `readable messages stay listed and files from after the damage are swept as before`() {
    val dir = folder.newFolder()
    val good = message(1)
    val listed = sealed(dir, good.id)
    val lost = sealed(dir, message(2).id)
    val old = sealed(dir, message(3).id, ageMs = 31 * day)
    File(dir, "index.json").writeText(CallMessageList.encode(listOf(good, message(2))).dropLast(20))
    val (index, rows) = start(dir)
    assertEquals(listOf(good), rows)
    val part = sealed(dir, message(4).id, suffix = ".part")
    val newer = sealed(dir, message(5).id, ageMs = -60_000L)
    index.sweep(dir, names(rows), now)
    assertEquals(listOf(true, true, false, false, false), listOf(listed, lost, old, part, newer).map { it.exists() })
  }

  @Test fun `a clock behind when the damage is found deletes nothing`() {
    val dir = folder.newFolder()
    val file = sealed(dir, message(1).id, ageMs = -day) // written while the clock was right, a day after "now"
    File(dir, "index.json").writeText("not json")
    val (index, _) = start(dir)
    index.sweep(dir, emptySet(), now)
    index.sweep(dir, emptySet(), now + 2 * day)
    assertTrue(file.exists())
  }

  @Test fun `a sound index still sweeps what it doesn't name`() {
    val dir = folder.newFolder()
    val stray = sealed(dir, message(1).id)
    File(dir, "index.json").writeText("[]")
    val (index, _) = start(dir)
    index.sweep(dir, emptySet(), now)
    assertFalse(stray.exists())
    assertFalse(File(dir, "index.json.unreadable").exists())
  }

  @Test fun `a read that failed once and an index never written again lose no row`() {
    val dir = folder.newFolder()
    sealed(dir, message(1).id)
    File(dir, "index.json").writeText(CallMessageList.encode(listOf(message(1))))
    val index = SealedIndex(".hpv", CallMessageLimits.KEEP_MS, "Test")
    assertEquals(listOf(message(1)), index.load(dir, { throw IOException("busy") }, CallMessageList::read))
    assertFalse(File(dir, "index.json").exists())
    assertEquals(listOf(message(1)), start(dir).second)
    index.forgetText(dir)
    assertEquals("The sender's name goes with a deleted message", 0L, File(dir, "index.json.unreadable").length())
  }

  @Test fun `an index that can't be moved is not written over and deletes nothing`() {
    val dir = folder.newFolder()
    val file = sealed(dir, message(1).id)
    File(dir, "index.json").writeText("not json")
    File(dir, "index.json.unreadable/full").mkdirs() // a folder in the way: the rename fails
    val (index, _) = start(dir)
    assertFalse(index.mayWrite(dir))
    index.sweep(dir, emptySet(), now)
    assertTrue(file.exists())
    assertEquals("not json", File(dir, "index.json").readText())
  }

  @Test fun `the received messages' store holds files from before a damaged index`() {
    val context = PrefsPortal(folder.root).context
    val dir = CallMessageStore.dir(context)
    File(dir, "index.json").writeText("[]")
    File(dir, "index.json.unreadable").writeText("not json")
    File(dir, "key.bin").writeText("key")
    val held = sealed(dir, message(1).id)
    val stray = sealed(dir, message(2).id, ageMs = -60_000L)
    CallMessageStore.prune(context, now) // its own time: Calling's clock comes with a main-thread Handler
    assertEquals(listOf(true, false, true), listOf(held, stray, File(dir, "key.bin")).map { it.exists() })
  }

  @Test fun `the phone outbox keeps uncollected messages for their week when its index is damaged`() {
    fun restart() = CallPhoneOutbox::class.java.getDeclaredField("cache").apply { isAccessible = true }.set(CallPhoneOutbox, null)
    val context = PrefsPortal(folder.root).context
    val dir = CallPhoneOutbox.dir(context)
    val size = CallMessageCrypto.sealedLength(1_000)
    fun waiting(n: Int) = PhoneOutMessage("%016x".format(n), "ph0123456789abcdef", "Kitchen", 5_000, size, 1, false, now - 60_000)
    val good = sealed(dir, waiting(1).id, ".hpt")
    val lost = sealed(dir, waiting(2).id, ".hpt")
    File(dir, "index.json").writeText(PhoneOutbox.encode(listOf(waiting(1), waiting(2))).dropLast(20))
    restart()
    try {
      repeat(2) {
        CallPhoneOutbox.prune(context)
        assertEquals(listOf(waiting(1)), CallPhoneOutbox.list(context))
        assertTrue(good.exists() && lost.exists())
        restart()
      }
      assertTrue(CallPhoneOutbox.delivered(context, waiting(1).phoneId, waiting(1).id))
      assertFalse(good.exists())
      lost.setLastModified(now - 8 * day)
      CallPhoneOutbox.prune(context)
      assertFalse("Not collected in seven days", lost.exists())
    } finally {
      restart()
    }
  }

  @Test fun `a clock behind at boot deletes no message that waits for a phone`() {
    fun restart() = CallPhoneOutbox::class.java.getDeclaredField("cache").apply { isAccessible = true }.set(CallPhoneOutbox, null)
    val context = PrefsPortal(folder.root).context
    val dir = CallPhoneOutbox.dir(context)
    val m = PhoneOutMessage("%016x".format(1), "ph0123456789abcdef", "Kitchen", 5_000, CallMessageCrypto.sealedLength(1_000), 1, false, now)
    val file = sealed(dir, m.id, ".hpt")
    val unlisted = sealed(dir, "%016x".format(2), ".hpt")
    File(dir, "index.json").writeText(PhoneOutbox.encode(listOf(m)))
    restart()
    try {
      for (behind in listOf(0L, SavedRows.CLOCK_SET_MS - 1)) CallPhoneOutbox.prune(context, behind)
      assertEquals(listOf(m), CallPhoneOutbox.list(context))
      assertTrue(file.exists() && unlisted.exists())
      CallPhoneOutbox.prune(context, now)
      assertEquals("The clock is set: as before", listOf(true, false), listOf(file, unlisted).map { it.exists() })
      CallPhoneOutbox.prune(context, now + 400 * day)
      assertTrue("The clock jumped: it didn't wait that long", file.exists())
      CallPhoneOutbox.prune(context, now)
      for (d in 1..7) CallPhoneOutbox.prune(context, now + d * day)
      assertTrue(file.exists())
      CallPhoneOutbox.prune(context, now + 8 * day)
      assertFalse(file.exists())
    } finally {
      restart()
    }
  }

  @Test fun `a clock that jumps ahead after the damage deletes no held file`() {
    val dir = folder.newFolder()
    val file = sealed(dir, message(1).id, ageMs = 10 * day)
    File(dir, "index.json").writeText("not json")
    var (index, _) = start(dir)
    fun look(at: Long) {
      val look = index.look(dir, at)
      index.looked(dir, at, look, rowsUncountedMs = 0L, rowsSaved = true)
      index.sweep(dir, emptySet(), at, look.uncountedMs)
    }
    look(now)
    val ahead = now + 1_000 * day
    look(ahead)
    assertTrue(file.exists())
    File(dir, "index.json").writeText("[]")
    index = start(dir).first // after a restart the clock is still wrong
    look(ahead + day / 4)
    assertTrue(file.exists() && File(dir, "index.json.unreadable").exists())
    look(now + day / 2)
    for (d in 1..19) look(now + d * day)
    assertTrue("Right again: thirty days by its own date", file.exists())
    for (d in 20..21) look(now + d * day)
    assertFalse(file.exists())
  }

  @Test fun `an index damaged while the clock is ahead still knows what its rows were owed`() {
    val dir = folder.newFolder()
    val file = sealed(dir, message(1).id)
    File(dir, "index.json").writeText(CallMessageList.encode(listOf(message(1))))
    val (index, _) = start(dir)
    val ahead = now + 1_000 * day
    index.looked(dir, ahead, index.look(dir, ahead), rowsUncountedMs = 1_000 * day, rowsSaved = true)
    File(dir, "index.json").writeText("not json")
    val (later, _) = start(dir)
    later.sweep(dir, emptySet(), ahead + 60_000L, later.look(dir, ahead + 60_000L).uncountedMs)
    assertTrue(file.exists())
  }

  @Test fun `a look that could not be written down is remembered until it can`() {
    val dir = folder.newFolder()
    val (index, _) = start(dir)
    index.looked(dir, now + day, index.look(dir, now + day), rowsUncountedMs = 0L, rowsSaved = false)
    assertFalse(File(dir, "clock").exists())
    assertEquals(now + day, index.look(dir, now + day).lastMs)
    index.looked(dir, now + 2 * day, index.look(dir, now + 2 * day), rowsUncountedMs = 5L, rowsSaved = true)
    assertEquals("${now + 2 * day} 5", File(dir, "clock").readText())
  }

  @Test fun `delete all leaves no message, no kept index and no key`() {
    val context = PrefsPortal(folder.root).context
    val dir = CallMessageStore.dir(context)
    val received = message(1)
    val sent = message(2).copy(outgoing = true, seen = true)
    listOf(received, sent).forEach { sealed(dir, it.id) }
    sealed(dir, message(3).id) // its row was lost with the damaged index
    for (name in listOf("index.json", "index.json.unreadable", "key.bin")) File(dir, name).writeText("Secret")
    @Suppress("UNCHECKED_CAST")
    val listed = CallMessageStore::class.java.getDeclaredField("mutable").apply { isAccessible = true }.get(CallMessageStore)
        as MutableStateFlow<List<CallMessage>>
    listed.value = listOf(received, sent)
    try {
      CallMessageStore.deleteAll(context)
      assertTrue(CallMessageStore.messages.value.isEmpty())
      val left = dir.listFiles()!!.filterNot { it.name == "index.json" }
      assertEquals(emptyList<String>(), left.map { it.name })
      File(dir, "index.json").takeIf { it.exists() }?.let { assertEquals("Only a new, empty index", "[]", it.readText()) }
      assertEquals(0L, CallMessageStore.bytesUsed(context))
    } finally {
      listed.value = emptyList()
    }
  }
}
