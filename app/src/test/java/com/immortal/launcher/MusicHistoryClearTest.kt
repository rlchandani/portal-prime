/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** "Clear on every Portal" between simulated Portals: real storage, signed messages, and a clock each. */
class MusicHistoryClearTest {
  private val key = ByteArray(32) { 7 }
  private val portals = mutableListOf<Portal>()
  private var trueMs = SavedRows.CLOCK_SET_MS + 16L * 24 * 60 * 60_000
  private var songs = 0

  private inner class Portal(val name: String, var aheadMs: Long = 0L) {
    var on = true
    var bootedMs = trueMs - 5 * DAY
    val sent = mutableListOf<String>()
    private val prefs = ScreensaverTestPrefs()
    private val replay = HouseholdMessage.ReplayGuard()
    private var nonce = 0
    var store = open()
    val now: Long get() = trueMs + aheadMs

    private fun open() = MusicHistoryStore({ prefs }, ::send, { now }, { trueMs - bootedMs })
    init { portals += this }

    private fun send(type: String, body: JSONObject): Boolean {
      sent += body.optString("action")
      val wire = HouseholdMessage.encode(HouseholdMessage(type, name, now, "$name-${nonce++}", body), key)
      portals.filter { it !== this && it.on }.forEach { it.hear(wire) }
      return true
    }
    private fun hear(wire: String) {
      HouseholdMessage.decode(wire, key, now, replay)?.let { store.receive(it.type, it.body) }
    }
    fun play(): String = "vid" + (++songs).toString().padStart(8, '0').also {
      store.played(MusicPlay("vid$it", "Song", "Artist", "", now, name)) }
    fun reboot() { bootedMs = trueMs; store = open().also { it.load() } }
    fun songs() = store.plays.value.map { it.videoId }.toSet()
    val repeats: Int get() = sent.count { it == MusicHistoryCodec.ACTION_CLEAR_AGAIN }
  }

  private fun later(ms: Long) { trueMs += ms }

  private fun song(n: Int, at: Long = trueMs - n) = MusicPlay("vid0000000$n", "Secret song", "Artist", "", at, "Kitchen")
  private fun store(prefs: ScreensaverTestPrefs, now: Long = trueMs) = MusicHistoryStore({ prefs }, { _, _ -> true }, { now }, { 0L })
  private fun ids(store: MusicHistoryStore) = store.plays.value.map { it.videoId }.toSet()

  @Test fun aSongFromAnotherPortalBeforeTheStartUpLoadDoesNotReplaceTheHistory() {
    val prefs = ScreensaverTestPrefs(mapOf("plays_v1" to MusicHistoryCodec.encodeList(listOf(song(1), song(2)))))
    store(prefs).receive(MusicHistoryCodec.PLAYED, MusicHistoryCodec.encodeWire(song(3)))
    assertEquals(setOf("vid00000001", "vid00000002", "vid00000003"), ids(store(prefs).also { it.load() }))
  }

  @Test fun aClockBehindAtBootDoesNotEmptyTheHistory() {
    val prefs = ScreensaverTestPrefs(mapOf("plays_v1" to MusicHistoryCodec.encodeList(listOf(song(1), song(2)))))
    store(prefs, now = DAY).played(song(3, at = DAY))
    assertEquals(setOf("vid00000001", "vid00000002", "vid00000003"), ids(store(prefs).also { it.load() }))
    val ahead = MusicHistoryCodec.encodeList(listOf(song(1), song(2, at = trueMs + DAY)))
    assertEquals("A play from the future still goes", listOf(song(1)), MusicHistoryCodec.decodeList(ahead, trueMs))
  }

  @Test fun aClearWhileTheClockIsBehindEmptiesTheHistoryHere() {
    val prefs = ScreensaverTestPrefs(mapOf("plays_v1" to MusicHistoryCodec.encodeList(listOf(song(1), song(2)))))
    val behind = store(prefs, now = DAY).also { it.load() }
    behind.receive(MusicHistoryCodec.CHANGE, MusicHistoryCodec.encodeChange(MusicHistoryCodec.Change.Clear(DAY)))
    assertEquals("Another Portal's clear says until when", 2, ids(behind).size)
    behind.clear()
    assertTrue(ids(behind).isEmpty())
    assertTrue(ids(store(prefs).also { it.load() }).isEmpty())
  }

  @Test fun aClearAlsoTakesASongFromAPortalWhoseClockIsALittleAhead() {
    val prefs = ScreensaverTestPrefs(mapOf("plays_v1" to MusicHistoryCodec.encodeList(listOf(song(1), song(2, at = trueMs + MINUTE)))))
    val store = store(prefs).also { it.load() }
    assertEquals(2, ids(store).size)
    store.clear()
    assertTrue(ids(store).isEmpty())
    assertTrue(ids(store(prefs).also { it.load() }).isEmpty())
  }

  @Test fun aDamagedHistoryKeepsItsReadableSongsAndTheTextUntilSomethingIsRemoved() {
    val raw = JSONArray().put(MusicHistoryCodec.encodeWire(song(1))).put("junk").put(MusicHistoryCodec.encodeWire(song(2))).toString()
    fun forgets(act: MusicHistoryStore.() -> Unit) {
      val prefs = ScreensaverTestPrefs(mapOf("plays_v1" to raw.dropLast(1)))
      val store = store(prefs)
      store.played(song(3))
      assertEquals(setOf("vid00000001", "vid00000002", "vid00000003"), ids(store))
      assertEquals(raw.dropLast(1), prefs.getString("plays_v1_damaged", null))
      store.act()
      assertNull(prefs.getString("plays_v1_damaged", null))
    }
    Mockito.mockStatic(Log::class.java).use {
      forgets { clear() }
      forgets { remove("vid00000001") }
    }
    assertTrue("It goes after thirty days", "music_history" to "plays_v1" in SavedRows.PLACES)
  }

  @Test fun aPortalThatWasOffCatchesUpWithTheNextPlayElsewhere() {
    val a = Portal("a"); val b = Portal("b")
    a.play(); b.on = false; later(MINUTE)
    a.store.clear(); later(DAY); b.on = true
    assertEquals(1, b.songs().size)
    val kept = a.play()
    assertEquals(setOf(kept), b.songs())
  }

  @Test fun anyPortalPassesAClearOnEvenWithItsClockALittleBehind() {
    val a = Portal("a"); val behind = Portal("behind", aheadMs = -MINUTE); val off = Portal("off")
    a.play(); off.on = false; later(MINUTE)
    a.store.clear(); a.on = false; off.on = true
    behind.play()
    assertEquals("the clear is still ahead of its clock", 0, behind.repeats)
    later(2 * MINUTE)
    behind.play()
    assertEquals(1, behind.repeats)
    assertTrue("vid00000001" !in off.songs())
  }

  @Test fun aClearPressedUnderAClockADayAheadNeverDeletesLaterSongs() {
    // Corrected soon after, or only once the wrong time is itself in the past.
    for (correctedAfter in listOf(HOUR, 2 * DAY)) {
      portals.clear()
      val a = Portal("a", aheadMs = DAY); val b = Portal("b")
      a.store.clear(); later(correctedAfter)
      a.aheadMs = 0L
      val kept = setOf(b.play(), b.play())
      later(DAY + HOUR)
      a.play()
      assertEquals(0, a.repeats)
      assertTrue(b.songs().containsAll(kept) && a.songs().containsAll(kept))
    }
  }

  @Test fun aNewClearAfterTheCorrectionReplacesTheWrongOne() {
    val a = Portal("a", aheadMs = DAY); val b = Portal("b"); val c = Portal("c")
    a.store.clear(); later(HOUR); a.aheadMs = 0L
    b.play(); c.on = false; later(MINUTE)
    a.store.clear()
    assertTrue(b.songs().isEmpty())
    c.on = true; later(MINUTE)
    val kept = a.play()
    assertEquals(setOf(kept), c.songs())
    // The other way round: the wrong one must not keep a peer's repeat from being applied here.
    val d = Portal("d", aheadMs = DAY)
    d.store.clear(); d.on = false; later(HOUR); d.aheadMs = 0L
    d.play(); later(MINUTE); b.store.clear(); d.on = true; later(MINUTE)
    val last = b.play()
    assertEquals(setOf(last), d.songs())
  }

  @Test fun aRepeatIsAppliedOnceSoSongsFromASlowClockStay() {
    val a = Portal("a"); val slow = Portal("slow", aheadMs = -100_000L)
    a.store.clear(); later(10_000L)
    val kept = slow.play()
    later(MINUTE); a.play(); a.play()
    assertEquals(2, a.repeats)
    assertTrue(kept in slow.songs() && kept in a.songs())
  }

  @Test fun aRebootKeepsWhatWasAppliedAndForgetsTheRepeat() {
    val a = Portal("a"); val slow = Portal("slow", aheadMs = -100_000L)
    a.store.clear(); later(10_000L)
    val kept = slow.play(); slow.reboot(); later(MINUTE); a.play()
    assertTrue(kept in slow.songs())
    a.reboot(); a.play()
    assertEquals(1, a.repeats)
  }

  @Test fun anOldClearIsLetGo() {
    val a = Portal("a")
    a.store.clear(); later(MusicHistoryStore.REPEAT_FOR_MS); a.play()
    assertEquals(0, a.repeats)
  }

  @Test fun aClearFromFarAheadIsRefused() {
    val a = Portal("a")
    val kept = a.play()
    for (action in listOf(MusicHistoryCodec.ACTION_CLEAR, MusicHistoryCodec.ACTION_CLEAR_AGAIN))
      a.store.receive(MusicHistoryCodec.CHANGE, JSONObject().put("action", action).put("at", a.now + DAY))
    assertEquals(setOf(kept), a.songs())
  }

  private companion object {
    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR
  }
}
