/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.MockedStatic
import org.mockito.Mockito

/** A full mailbox: a watched message makes room for a new one, an unwatched one never does. */
class CallMessageRoomTest {
  @get:Rule val folder = TemporaryFolder()
  private lateinit var log: MockedStatic<Log>
  private lateinit var context: Context
  private val now = SavedRows.CLOCK_SET_MS + 16L * 24 * 60 * 60_000
  private val kitchen = "11111111-1111-1111-1111-111111111111"
  private val den = "22222222-2222-2222-2222-222222222222"
  private val newId = "0123456789abcdef"
  private val household = ByteArray(HouseholdKey.SIZE) { 7 }
  private val perRoom = CallMessageLimits.MAX_PER_SENDER

  @Before fun start() {
    log = Mockito.mockStatic(Log::class.java)
    context = PrefsPortal(folder.root).context
    HouseholdKey.set(context, household)
    field(CallMessageStore::class.java, "app").set(CallMessageStore, context)
    // The Keystore isn't there in a unit test: the data key is as if it had been opened already.
    val box = field(CallMessageKeys::class.java, "box").get(CallMessageKeys)
    field(CallMessageKeyBox::class.java, "cached").set(box, ByteArray(32) { 9 })
  }

  @After fun stop() {
    stored().value = emptyList()
    field(CallMessageStore::class.java, "app").set(CallMessageStore, null)
    val box = field(CallMessageKeys::class.java, "box").get(CallMessageKeys)
    field(CallMessageKeyBox::class.java, "cached").set(box, null)
    log.close()
  }

  private fun field(owner: Class<*>, name: String): java.lang.reflect.Field = owner.getDeclaredField(name).apply { isAccessible = true }

  @Suppress("UNCHECKED_CAST")
  private fun stored(): MutableStateFlow<List<CallMessage>> =
      field(CallMessageStore::class.java, "mutable").get(CallMessageStore) as MutableStateFlow<List<CallMessage>>

  /** Number [n] is [n] minutes old, so the highest number is the oldest. */
  private fun msg(n: Int, seen: Boolean, from: String = kitchen, outgoing: Boolean = false): CallMessage =
      CallMessage("%016x".format(n), from, "Kitchen", now - n * 60_000L, 5_000, 4, seen = seen, outgoing = outgoing)

  private fun ids(vararg n: Int): Set<String> = n.map { "%016x".format(it) }.toSet()

  private fun room(list: List<CallMessage>, playing: Set<String> = emptySet(), nowMs: Long = now): Set<String>? =
      CallMessageList.makeRoom(list, kitchen, playing, nowMs)

  private fun fill(list: List<CallMessage>) {
    list.forEach { File(CallMessageStore.dir(context), it.id + ".hpv").writeText("seal") }
    stored().value = list
  }

  private fun exists(id: String): Boolean = File(CallMessageStore.dir(context), "$id.hpv").exists()

  private fun receive(during: () -> Unit = {}): CallMessageRefusal? {
    val plain = ByteArray(1_000) { 3 }
    val body = ByteArrayOutputStream()
    CallMessageCrypto.seal(CallMessageCrypto.transitKey(household, newId), newId, ByteArrayInputStream(plain), plain.size.toLong(), body)
    val put = CallMessageWire.Put(newId, den, "Kitchen", 5_000, body.size().toLong(), 1, audioOnly = false)
    return CallMessageStore.receive(context, CallMessageWire.Verified(put, kitchen, "nonce"), on = true, now = now) { out ->
      during()
      out.write(body.toByteArray())
      body.size().toLong()
    }
  }

  @Test fun nothingGoesWhileThereIsRoom() {
    assertEquals(emptySet<String>(), room((1 until perRoom).map { msg(it, seen = true) }))
    val sent = (100..150).map { msg(it, seen = true, outgoing = true) }
    assertEquals("Sent copies don't count", emptySet<String>(), room(sent))
  }

  @Test fun theOldestWatchedOneOfThatRoomGoes() {
    assertEquals(ids(perRoom), room((1..perRoom).map { msg(it, seen = true) }))
    assertEquals("The older ones are unwatched", ids(3), room((1..perRoom).map { msg(it, seen = it <= 3) }))
    val others = (20..25).map { msg(it, seen = true, from = den) }
    assertEquals("Another room's older ones stay", ids(perRoom), room((1..perRoom).map { msg(it, seen = true) } + others))
  }

  @Test fun unwatchedOnesNeverMakeRoom() {
    val unwatched = (1..perRoom).map { msg(it, seen = false) }
    assertNull(room(unwatched))
    assertNull("Another room's watched ones don't help", room(unwatched + msg(20, seen = true, from = den)))
    assertEquals(CallMessageRefusal.FULL, CallMessageList.canAccept(unwatched, newId, 10, 1_000, Long.MAX_VALUE, true, kitchen))
    assertNull(CallMessageList.canAccept(unwatched.drop(1) + msg(20, seen = true), newId, 10, 1_000, Long.MAX_VALUE, true, kitchen))
  }

  @Test fun theOnePlayingIsSkipped() {
    val watched = (1..perRoom).map { msg(it, seen = true) }
    assertEquals(ids(perRoom - 1), room(watched, playing = ids(perRoom)))
    assertNull(room((1..perRoom).map { msg(it, seen = it == 4) }, playing = ids(4)))
  }

  @Test fun nothingGoesWhileTheClockIsBehind() {
    assertNull(room((1..perRoom).map { msg(it, seen = true) }, nowMs = SavedRows.CLOCK_SET_MS - 1))
    assertEquals(emptySet<String>(), room(listOf(msg(1, seen = true)), nowMs = 0))
  }

  @Test fun inAFullStoreTheOldestWatchedOfAllGoes() {
    val rooms = (1..CallMessageLimits.MAX_STORED).map { msg(it, seen = it != CallMessageLimits.MAX_STORED, from = "room-${it % 8}") }
    assertEquals(ids(CallMessageLimits.MAX_STORED - 1), room(rooms))
    assertNull(room(rooms.map { it.copy(seen = false) }))
    // Both limits at once: the one that goes for the room makes room in the store too.
    val both = (1..perRoom).map { msg(it, seen = true) } +
        (perRoom + 1..CallMessageLimits.MAX_STORED).map { msg(it, seen = true, from = "room-${it % 8}") }
    assertEquals(ids(perRoom), room(both))
  }

  @Test fun theEleventhMessageArrivesAndTheOldestWatchedOneGoesWithItsFile() {
    fill((1..perRoom).map { msg(it, seen = it >= 8) })
    assertNull(receive(during = { assertTrue("Not before the new one is stored", exists(msg(perRoom, true).id)) }))
    assertEquals(setOf(newId) + ids(1, 2, 3, 4, 5, 6, 7, 8, 9), CallMessageStore.messages.value.map { it.id }.toSet())
    assertTrue(exists(newId))
    assertFalse(exists(msg(perRoom, true).id))
    assertFalse(CallMessageStore.messages.value.first { it.id == newId }.seen)
  }

  @Test fun aFailedUploadCostsNothing() {
    val before = (1..perRoom).map { msg(it, seen = true) }
    fill(before)
    assertThrows(IOException::class.java) { receive(during = { throw IOException("connection lost") }) }
    assertEquals(before, CallMessageStore.messages.value)
    assertTrue(before.all { exists(it.id) })
    assertFalse(exists(newId))
  }

  @Test fun anIndexThatCannotBeWrittenCostsNothingAndTheSenderIsTold() {
    val before = (1..perRoom).map { msg(it, seen = true) }
    fill(before)
    val index = File(CallMessageStore.dir(context), "index.json")
    File(index, "full").mkdirs() // a folder in the way: the rename fails
    assertThrows(IOException::class.java) { receive() }
    assertEquals(before, CallMessageStore.messages.value)
    assertTrue(before.all { exists(it.id) })
    assertFalse(exists(newId))
    index.deleteRecursively()
    assertNull(receive())
    assertTrue(CallMessageList.decode(index.readText()).any { it.id == newId })
    assertFalse(exists(before.last().id))
  }

  @Test fun whenTheIndexCannotBeWrittenOnlyExpiredMessagesGo() {
    val day = 24 * 60 * 60_000L
    val expired = msg(1, seen = false).copy(atMs = now - 31 * day)
    val expiredToo = msg(2, seen = true).copy(atMs = now - 40 * day)
    // Over the limit: the oldest watched one would go if the index could be written.
    val rest = (3..CallMessageLimits.MAX_STORED + 3).map { msg(it, seen = true, from = "room-${it % 8}") }
    fill(rest + expired + expiredToo)
    val dir = CallMessageStore.dir(context)
    val index = File(dir, "index.json")
    File(index, "full").mkdirs() // a folder in the way: the rename fails
    File(dir, "clock").writeText("${now - 60_000L}")
    CallMessageStore.prune(context, now)
    assertEquals(rest, CallMessageStore.messages.value)
    assertTrue(rest.all { exists(it.id) })
    assertFalse(exists(expired.id) || exists(expiredToo.id))

    index.deleteRecursively()
    CallMessageStore.prune(context, now + 60_000L)
    assertEquals("As soon as it can be written", rest.dropLast(1).map { it.id }, CallMessageList.read(index.readText()).rows.map { it.id })
    assertFalse(exists(rest.last().id))
  }

  @Test fun whenTheIndexCannotBeWrittenADeletedMessageStaysAway() {
    val kept = msg(1, seen = true)
    val deleted = msg(2, seen = true)
    fill(listOf(kept, deleted)) // as read from an index that was never written after the delete
    val dir = CallMessageStore.dir(context)
    File(dir, deleted.id + ".hpv").delete()
    val index = File(dir, "index.json")
    File(index, "full").mkdirs()
    CallMessageStore.prune(context, now)
    assertEquals(listOf(kept.id), CallMessageStore.messages.value.map { it.id })
    index.deleteRecursively()
    CallMessageStore.prune(context, now + 60_000L)
    assertEquals(listOf(kept.id), CallMessageList.read(index.readText()).rows.map { it.id })
  }

  @Test fun whenTheIndexCannotBeWrittenAJumpStillExpiresNothing() {
    val unwatched = msg(1, seen = false)
    fill(listOf(unwatched))
    val dir = CallMessageStore.dir(context)
    val index = File(dir, "index.json")
    File(index, "full").mkdirs()
    File(dir, "clock").writeText("$now")
    val day = 24 * 60 * 60_000L
    for (later in listOf(now + 1_000 * day, now + 1_000 * day + 60_000L, now + 120_000L)) {
      CallMessageStore.prune(context, later)
      assertEquals(listOf(unwatched.id), CallMessageStore.messages.value.map { it.id })
      assertTrue(exists(unwatched.id))
    }
    index.deleteRecursively()
    CallMessageStore.prune(context, now + 180_000L)
    // The minute between the two jumps can't be told from them: it doesn't count.
    assertEquals("${now + 180_000L} 60000", File(dir, "clock").readText())
    assertEquals(listOf(unwatched.id), CallMessageList.read(index.readText()).rows.map { it.id })
  }

  @Test fun theStoreRemembersTheClockAcrossLooksSoAJumpDeletesNothing() {
    val unwatched = msg(1, seen = false)
    fill(listOf(unwatched))
    CallMessageStore.prune(context, now)
    val ahead = now + 1_000L * CallMessageLimits.LOOK_GAP_MS
    for (later in listOf(ahead, ahead + 60_000L, 5_000L, now + 60_000L)) {
      CallMessageStore.prune(context, later)
      assertEquals(listOf(unwatched.id), CallMessageStore.messages.value.map { it.id })
      assertTrue(exists(unwatched.id))
    }
  }

  @Test fun aPruneBetweenTheUploadAndItsRowDeletesNothing() {
    val lock = field(CallMessageStore::class.java, "lock").get(CallMessageStore)
    val locked = CountDownLatch(1)
    // Gets the lock before the upload does and holds it until the upload waits for it.
    val pruner = Thread {
      synchronized(lock) {
        locked.countDown()
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)
        while (!exists(newId) && System.nanoTime() < until) Thread.sleep(5)
        CallMessageStore.prune(context, now)
      }
    }
    assertNull(receive(during = {
      pruner.start()
      assertTrue(locked.await(5, TimeUnit.SECONDS))
    }))
    pruner.join()
    assertEquals(listOf(newId), CallMessageStore.messages.value.map { it.id })
    assertTrue("Stored is what the sender was told", exists(newId))
  }

  @Test fun deleteAllTakesOnlyWhatWasShownWhenItWasArmed() {
    val before = listOf(msg(1, seen = true), msg(2, seen = false))
    fill(before)
    val shown = before.map { it.id }.toSet()
    assertNull(receive(during = { assertEquals(DeleteAllResult.ARRIVING, CallMessageStore.deleteAllShown(context, shown)) }))
    assertEquals("It is there now", DeleteAllResult.CHANGED, CallMessageStore.deleteAllShown(context, shown))
    assertEquals(shown + newId, CallMessageStore.messages.value.map { it.id }.toSet())
    assertTrue(exists(newId) && before.all { exists(it.id) })
    assertEquals("Asked again, about all three", DeleteAllResult.DONE, CallMessageStore.deleteAllShown(context, shown + newId))
    assertEquals(emptyList<CallMessage>(), CallMessageStore.messages.value)
    assertFalse(exists(newId) || before.any { exists(it.id) })
  }

  @Test fun oneOpenedDuringTheUploadStaysAndTheNewOneIsRefused() {
    val before = (1..perRoom).map { msg(it, seen = it == perRoom) }
    val opened = before.last().id
    fill(before)
    try {
      assertEquals(CallMessageRefusal.FULL, receive(during = { CallMessageStore.openPlaying(opened) }))
      assertEquals(before, CallMessageStore.messages.value)
      assertTrue(exists(opened))
      assertFalse("Nothing is left of the refused one", exists(newId))
    } finally {
      CallMessageStore.closePlaying(opened)
    }
    assertNull("Closed: it may go", receive())
    assertFalse(exists(opened))
  }
}
