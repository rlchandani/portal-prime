/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.settings.BoolSpec
import com.immortal.launcher.settings.NoteOnHomeSettings
import com.immortal.launcher.settings.SettingsPresentation
import com.immortal.launcher.settings.SettingsSyncCatalog
import com.immortal.launcher.settings.effectiveScope
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The note saved in Tools › Notes on this Portal's Home, through the real switch and the real store. */
class NoteOnHomeTest {
  private val portal = PrefsPortal()
  private val context = portal.context
  private val zone = ZoneId.of("America/Los_Angeles")
  private var now = LocalDateTime.of(2026, 11, 7, 19, 30).atZone(zone).toInstant().toEpochMilli()
  private val phoneNote = HomeNote("n1", "Phone", now - 60_000, text = "Swim bag")
  private val told = mutableListOf<String>()

  private val savedClock = HomeNoteStore.clock
  private val savedZone = HomeNoteStore.zone
  private val savedTell = ShareFeature.tellPortals

  @Before fun setUp() {
    restart()
    HomeNoteStore.clock = { now }
    HomeNoteStore.zone = { zone }
    ShareFeature.tellPortals = { _, body -> told += body.getString("op") + " " + body.getString("id") }
  }

  @After fun tearDown() {
    HomeNoteStore.clock = savedClock
    HomeNoteStore.zone = savedZone
    ShareFeature.tellPortals = savedTell
    restart()
  }

  /** The store forgets what it read, as after a restart; the preference files stay. */
  private fun restart() =
      HomeNoteStore::class.java.getDeclaredField("loaded").apply { isAccessible = true }.setBoolean(null, false)

  private fun switch(on: Boolean) = NoteOnHomeSettings.domain.apply(context, JSONObject().put("enabled", on))
  private fun onHome() = HomeNoteStore.current(context).active
  private fun texts() = onHome().map { it.text }

  @Test fun offItChangesNothingAtAll() {
    assertFalse(NoteOnHomeConfig.load(context).enabled)
    NoteOnHome.saved(context, "Dinner is in the oven")
    NoteOnHome.saved(context, "")
    assertEquals(0, portal.prefs("immortal_share_notes").writeCount)
    assertTrue(onHome().isEmpty())
  }

  @Test fun turningItOnWaitsForTheNextSave() {
    NotesConfig.saveText(context, "An old note")
    switch(true)
    assertTrue(onHome().isEmpty())
  }

  @Test fun savingTwiceShowsOnlyTheNewestText() {
    switch(true)
    NoteOnHome.saved(context, "Dinner is in the oven")
    now += 60_000
    NoteOnHome.saved(context, "Dinner is in the fridge")
    assertEquals(listOf("Dinner is in the fridge"), texts())
    assertEquals(now, onHome().single().at)
  }

  @Test fun theSameTextSavedAfterADismissShowsAgain() {
    switch(true)
    NoteOnHome.saved(context, "Dinner")
    val first = onHome().single().id
    ShareFeature.dismiss(context, first)
    assertTrue(onHome().isEmpty())
    NoteOnHome.saved(context, "Dinner")
    assertEquals(listOf("Dinner"), texts())
    assertNotEquals(first, onHome().single().id)
  }

  @Test fun clearBlankAndSwitchOffTakeOnlyThatNoteFromHome() {
    HomeNoteStore.add(context, phoneNote)
    val takeAway = listOf<() -> Unit>({ NoteOnHome.saved(context, "") }, { NoteOnHome.saved(context, " \n") }, { switch(false) })
    takeAway.forEach { leave ->
      switch(true)
      NoteOnHome.saved(context, "Dinner")
      assertEquals(listOf("Swim bag", "Dinner"), texts())
      leave()
      assertEquals(listOf(phoneNote), onHome())
    }
  }

  @Test fun dismissingItOnHomeKeepsTheTextInTools() {
    switch(true)
    NotesConfig.saveText(context, "Dinner")
    NoteOnHome.saved(context, "Dinner")
    ShareFeature.dismiss(context, onHome().single().id)
    assertEquals("Dinner", NotesConfig.loadText(context))
  }

  @Test fun otherPortalsHearAboutPhoneNotesOnly() {
    switch(true)
    NoteOnHome.saved(context, "Dinner")
    val mine = onHome().single().id
    ShareFeature.dismiss(context, mine)
    ShareFeature.undo(context, mine)
    assertEquals(listOf("Dinner"), texts())
    assertTrue(told.isEmpty())
    HomeNoteStore.add(context, phoneNote)
    ShareFeature.dismiss(context, phoneNote.id)
    ShareFeature.undo(context, phoneNote.id)
    assertEquals(listOf("gone n1", "back n1"), told)
  }

  @Test fun itIsStillThereAfterARestartAndLeavesAtFour() {
    switch(true)
    NoteOnHome.saved(context, "Dinner")
    val before = onHome()
    restart()
    assertEquals(before, onHome())
    now = LocalDateTime.of(2026, 11, 8, 4, 0).atZone(zone).toInstant().toEpochMilli()
    HomeNoteStore.clearIfDue(context)
    assertTrue(onHome().isEmpty())
  }

  private fun source(name: String): String =
      File(listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
          .first { it.exists() }, name).readText()

  @Test fun saveAndClearInToolsBothReachHomeAfterTheTextIsStored() {
    val tools = source("ApprovedToolsAudio.kt")
    assertTrue(Regex("""NotesConfig\.saveText\(context, text\)\s+NoteOnHome\.saved\(context, text\)""").containsMatchIn(tools))
    assertTrue(Regex("""NotesConfig\.clearText\(context\)\s+NoteOnHome\.saved\(context, ""\)""").containsMatchIn(tools))
  }

  @Test fun guestsSeeNeitherToolsNotesNorTheNotesOnHome() {
    val before = GuestMode.state.value
    try {
      GuestMode.set(GuestModeState(active = true, untilMs = null))
      assertTrue(GuestMode.hides(GuestContent.NOTES) && GuestMode.hides(GuestContent.SHARED_PHOTO_NOTES))
    } finally {
      GuestMode.set(before)
    }
    val home = source("ShareHomeNotes.kt")
    assertTrue("val guestsHideNotes = rememberGuestHides(GuestContent.SHARED_PHOTO_NOTES)" in home)
    assertTrue("HomeNoteDeck.of(notes.active, pick, guestsHide = guestsHideNotes)" in home)
    assertEquals(HomeNoteDeck(), HomeNoteDeck.of(listOf(phoneNote), HomeNotePick(), guestsHide = true))
  }

  @Test fun theSwitchIsExperimentalOnThisPortalOnlyAndExplainsItself() {
    val spec = NoteOnHomeSettings.domain.specs.single() as BoolSpec<*>
    assertSame(FeatureRegistry.NOTE_ON_HOME, spec.feature)
    assertEquals(FeatureStage.EXPERIMENTAL, FeatureRegistry.NOTE_ON_HOME.stage)
    assertFalse(spec.effectiveScope.synced)
    assertTrue("noteonhome.enabled" in SettingsSyncCatalog.NEVER_SYNC)
    assertEquals(SettingsPageIds.HOME, settingsControlHome("noteonhome.enabled"))
    assertTrue("4:00 AM" in spec.help!!)
    assertEquals(spec.help, SettingsPresentation.conciseHelp("noteonhome", spec.key, spec.help))
  }
}
