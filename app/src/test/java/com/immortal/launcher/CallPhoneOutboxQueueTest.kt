/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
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

/** A message for a phone is there once its sender was told so, and leaves nothing behind when it isn't. */
class CallPhoneOutboxQueueTest {
  @get:Rule val folder = TemporaryFolder()
  private lateinit var log: MockedStatic<Log>
  private lateinit var context: Context
  private val now = SavedRows.CLOCK_SET_MS + 16L * 24 * 60 * 60_000
  private val key = ByteArray(HouseholdKey.SIZE) { 7 }
  private val plain = 1_000

  @Before fun start() {
    log = Mockito.mockStatic(Log::class.java)
    context = PrefsPortal(folder.root).context
    restart()
  }

  @After fun stop() {
    restart()
    log.close()
  }

  private fun restart() {
    CallPhoneOutbox::class.java.getDeclaredField("cache").apply { isAccessible = true }.set(CallPhoneOutbox, null)
  }

  private fun message(n: Int, at: Long = now): PhoneOutMessage =
      PhoneOutMessage("%016x".format(n), "ph0123456789abcdef", "Kitchen", 5_000, CallMessageCrypto.sealedLength(plain.toLong()), 1, false, at)

  private fun take(): File = File(folder.root, "take.mp4").apply { writeBytes(ByteArray(plain) { 3 }) }

  private fun sealed(m: PhoneOutMessage): File = File(CallPhoneOutbox.dir(context), m.id + ".hpt")

  @Test fun anIndexThatCannotBeWrittenIsAFailureAndLeavesNothingOfTheMessage() {
    val old = message(1)
    val expired = message(2, at = now - PhoneOutbox.KEEP_MS)
    val dir = CallPhoneOutbox.dir(context)
    val index = File(dir, "index.json")
    for (m in listOf(old, expired)) sealed(m).writeText("seal")
    index.writeText(PhoneOutbox.encode(listOf(old, expired)))
    File(dir, "clock").writeText("$now 0") // no jump since
    assertEquals(listOf(old, expired), CallPhoneOutbox.list(context))
    index.delete()
    File(index, "full").mkdirs() // a folder in the way: the rename fails
    val new = message(3, at = now + 60_000L)
    assertThrows(IOException::class.java) { CallPhoneOutbox.enqueue(context, key, take(), new) }
    assertEquals(listOf(old, expired), CallPhoneOutbox.list(context))
    assertTrue(sealed(old).exists() && sealed(expired).exists())
    assertFalse(sealed(new).exists() || File(dir, new.id + ".part").exists())

    index.deleteRecursively()
    assertNull(CallPhoneOutbox.enqueue(context, key, take(), new))
    restart()
    assertEquals(listOf(old, new), CallPhoneOutbox.list(context))
    assertFalse("Past its week", sealed(expired).exists())
  }

  @Test fun aPruneAtAnyMomentOfTheQueueingDeletesNothing() {
    val m = message(1)
    val take = take()
    val home = File(folder.root, "no_backup")
    val caller = Thread.currentThread()
    var prunes = 0
    // The outbox asks for its folder at every step: each time a prune tries to get in from another thread.
    Mockito.`when`(context.noBackupFilesDir).thenAnswer {
      if (Thread.currentThread() === caller) {
        prunes++
        Thread { CallPhoneOutbox.prune(context, now) }.apply { start(); join(200) }
      }
      home
    }
    assertNull(CallPhoneOutbox.enqueue(context, key, take, m))
    assertTrue(prunes > 3)
    CallPhoneOutbox.prune(context, now)
    assertEquals(listOf(m), CallPhoneOutbox.list(context))
    assertEquals(m.sealedBytes, sealed(m).length())
  }
}
