/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.`when`

/** "A voice memo is waiting" on Home, through the real switch, the real store and a real file. */
class MemoOnHomeTest {
  private val portal = PrefsPortal()
  private val context = portal.context
  private val dir = Files.createTempDirectory("memo-on-home-").toFile()
  private val zone = ZoneId.of("America/Los_Angeles")
  private var now = LocalDateTime.of(2026, 11, 7, 17, 12).atZone(zone).toInstant().toEpochMilli()
  private val told = mutableListOf<String>()

  private val savedClock = HomeNoteStore.clock
  private val savedZone = HomeNoteStore.zone
  private val savedTell = ShareFeature.tellPortals

  @Before fun setUp() {
    `when`(context.filesDir).thenReturn(dir)
    restart()
    HomeNoteStore.clock = { now }
    HomeNoteStore.zone = { zone }
    ShareFeature.tellPortals = { _, body -> told += body.getString("id") }
  }

  @After fun tearDown() {
    HomeNoteStore.clock = savedClock
    HomeNoteStore.zone = savedZone
    ShareFeature.tellPortals = savedTell
    restart()
    dir.deleteRecursively()
  }

  private fun restart() =
      HomeNoteStore::class.java.getDeclaredField("loaded").apply { isAccessible = true }.setBoolean(null, false)

  private fun onHome() = HomeNoteStore.current(context).active

  /** A recording that ends with [bytes] saved; null is one that failed. */
  private fun record(bytes: Int?) {
    val before = MemoOnHome.saved(context)
    if (bytes != null) NotesConfig.audioFile(context).writeBytes(ByteArray(bytes))
    MemoOnHome.settled(context, before)
  }

  private fun delete() {
    val before = MemoOnHome.saved(context)
    NotesConfig.clearAudio(context)
    MemoOnHome.settled(context, before)
  }

  @Test fun offItWritesNothing() {
    assertFalse(NoteOnHomeConfig.memoEnabled(context))
    record(10)
    delete()
    assertEquals(0, portal.prefs("immortal_share_notes").writeCount)
    assertTrue(onHome().isEmpty())
  }

  @Test fun theTwoSwitchesAreIndependent() {
    NoteOnHomeConfig.setMemoEnabled(context, true)
    assertFalse(NoteOnHomeConfig.load(context).enabled)
    NoteOnHomeConfig.setMemoEnabled(context, false)
    NoteOnHomeConfig.setEnabled(context, true)
    assertFalse(NoteOnHomeConfig.memoEnabled(context))
  }

  @Test fun aRecordingIsAnnouncedWithItsTimeAndANewOneRenewsIt() {
    NoteOnHomeConfig.setMemoEnabled(context, true)
    record(10)
    val first = onHome().single()
    assertEquals("A voice memo is waiting", first.summary)
    assertEquals("Left here · 5:12 PM", HomeNoteTime.byline(first, zone, use24 = false))
    ShareFeature.dismiss(context, first.id)
    now += 60_000
    record(20)
    assertEquals(now, onHome().single().at)
    assertNotEquals(first.id, onHome().single().id)
    assertTrue("the earlier line can't come back", HomeNoteStore.current(context).gone.isEmpty())
  }

  @Test fun aFailedRecordingChangesNothing() {
    NoteOnHomeConfig.setMemoEnabled(context, true)
    record(null)
    assertTrue(onHome().isEmpty())
    record(10)
    val line = onHome()
    now += 60_000
    record(null)
    assertEquals(line, onHome())
    ShareFeature.dismiss(context, line.single().id)
    record(null)
    assertTrue("a dismissed line stays away", onHome().isEmpty())
  }

  @Test fun theWrittenNoteAndTheMemoNeverPushEachOtherOut() {
    NoteOnHomeConfig.setEnabled(context, true)
    NoteOnHomeConfig.setMemoEnabled(context, true)
    NoteOnHome.saved(context, "Dinner")
    now += 1_000
    record(10)
    now += 1_000
    NoteOnHome.saved(context, "Dinner at six")
    assertEquals(listOf("A voice memo is waiting", "Dinner at six"), onHome().map { it.text })
    NoteOnHome.saved(context, "")
    assertEquals(listOf(true), onHome().map { it.isMemo })
    NoteOnHome.saved(context, "Dinner")
    delete()
    assertEquals(listOf("Dinner"), onHome().map { it.text })
  }

  @Test fun dismissingKeepsTheRecordingAndUndoBringsTheLineBack() {
    NoteOnHomeConfig.setMemoEnabled(context, true)
    record(10)
    val id = onHome().single().id
    ShareFeature.dismiss(context, id)
    assertTrue(NotesConfig.hasAudioNote(context))
    ShareFeature.undo(context, id)
    assertEquals(id, onHome().single().id)
    ShareFeature.dismiss(context, id)
    delete()
    ShareFeature.undo(context, id)
    assertTrue("no line about a deleted memo", onHome().isEmpty())
  }

  @Test fun noPhoneAndNoOtherPortalHearsOfIt() {
    NoteOnHomeConfig.setMemoEnabled(context, true)
    record(10)
    val id = onHome().single().id
    assertTrue(HomeNoteStore.current(context).recent().isEmpty())
    ShareFeature.dismiss(context, id)
    ShareFeature.undo(context, id)
    assertTrue(told.isEmpty())
  }

  @Test fun itSurvivesARestartLeavesAtFourAndWithTheSwitch() {
    NoteOnHomeConfig.setMemoEnabled(context, true)
    record(10)
    val line = onHome()
    restart()
    assertEquals(line, onHome())
    NoteOnHomeConfig.setMemoEnabled(context, false)
    MemoOnHome.settingsChanged(context)
    assertTrue(onHome().isEmpty())
    NoteOnHomeConfig.setMemoEnabled(context, true)
    record(20)
    now = LocalDateTime.of(2026, 11, 8, 4, 0).atZone(zone).toInstant().toEpochMilli()
    HomeNoteStore.clearIfDue(context)
    assertTrue(onHome().isEmpty())
    assertTrue(NotesConfig.hasAudioNote(context))
  }

  @Test fun guestsDoNotSeeTheLine() =
      assertEquals(HomeNoteDeck(), HomeNoteDeck.of(listOf(HomeNote.memo(now, "a")), HomeNotePick(), guestsHide = true))

  /** No Compose on the JVM, so the page's three calls are read from the source. */
  @Test fun toolsReportsEveryStoppedRecordingAndEveryDeletion() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    val tools = File(root, "ApprovedToolsAudio.kt").readText()
    val stop = tools.substringAfter("fun stopAudio()").substringBefore("val policy =")
    assertTrue(stop.indexOf("audio.stopAsync") in 0 until stop.indexOf("if (wasRecording) MemoOnHome.afterAudioWork("))
    val begin = tools.substringAfter("fun beginRecording()").substringBefore("audio.startRecordingAsync")
    assertTrue("savedMemo = MemoOnHome.saved(context)" in begin)
    val delete = tools.substringAfter("val before = MemoOnHome.saved(context)")
    assertTrue(delete.indexOf("audio.deleteMemoAsync") in 0 until delete.indexOf("MemoOnHome.afterAudioWork("))
  }
}
