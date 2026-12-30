/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeNotesTest {
  private val zone = ZoneId.of("America/Los_Angeles")
  private fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 11, day, h, m).atZone(zone).toInstant().toEpochMilli()
  private val note = HomeNote("n1", "Rohit's Pixel", at(7, 18, 10), text = "Swim bag")

  @Test fun addingTheSameNoteTwiceKeepsOneNote() {
    val notes = HomeNotes().add(note).add(note)
    assertEquals(listOf(note), notes.active)
    assertEquals("shown", notes.stateOf("n1"))
  }

  @Test fun dismissThenUndoPutsTheNoteBack() {
    val dismissed = HomeNotes().add(note).dismiss("n1", at(7, 18, 20))
    assertTrue(dismissed.active.isEmpty())
    assertEquals("dismissed", dismissed.stateOf("n1"))
    assertEquals(listOf(note), dismissed.undo("n1").active)
    assertEquals("shown", dismissed.undo("n1").stateOf("n1"))
  }

  @Test fun aRepeatedPostDoesNotResurrectADismissedNote() {
    assertTrue(HomeNotes().add(note).dismiss("n1", at(7, 19)).add(note).active.isEmpty())
  }

  @Test fun notesClearAtFourAmAfterTheyArrived() {
    val notes = HomeNotes().add(note)
    assertEquals(listOf(note), notes.clearOvernight(at(8, 3, 59), zone).active)
    val cleared = notes.clearOvernight(at(8, 4, 0), zone)
    assertTrue(cleared.active.isEmpty())
    assertEquals("cleared", cleared.stateOf("n1"))
    assertEquals(at(8, 4), cleared.gone.single().at)
  }

  @Test fun aNoteLeftAtThreeAmClearsTheNextNightNotAnHourLater() {
    assertEquals(at(8, 4), HomeNoteTime.overnightAfter(at(8, 3), zone))
    assertEquals(at(9, 4), HomeNoteTime.overnightAfter(at(8, 4), zone))
  }

  @Test fun putBackRestoresAClearedNoteFromTools() {
    val back = HomeNotes().add(note).clearOvernight(at(8, 5), zone).undo("n1")
    assertEquals(listOf(note), back.active)
  }

  @Test fun retractedFromThePhoneIsRecordedAsSuch() {
    val notes = HomeNotes().add(note).retract("n1", at(7, 18, 11))
    assertEquals("retracted", notes.stateOf("n1"))
    assertNull(HomeNotes().stateOf("missing"))
  }

  @Test fun activeAndHistoryAreBounded() {
    var notes = HomeNotes()
    repeat(20) { notes = notes.add(note.copy(id = "n$it", at = note.at + it)).dismiss("n$it", note.at + it) }
    assertEquals(HomeNotes.MAX_GONE, notes.gone.size)
    repeat(10) { notes = notes.add(note.copy(id = "a$it", at = note.at + it)) }
    assertEquals(HomeNotes.MAX_ACTIVE, notes.active.size)
    assertEquals("a9", HomeNoteDeck.of(notes.active, HomeNotePick(), guestsHide = false).front?.id)
  }

  @Test fun bylineUsesThePairingNameAndLocalTime() {
    assertEquals("From Rohit's Pixel · 6:10 PM", HomeNoteTime.byline(note, zone, use24 = false))
    assertEquals("From Rohit's Pixel · 18:10", HomeNoteTime.byline(note, zone, use24 = true))
  }

  @Test fun placementPrefersAFreeSlotThenTheStripAndHidesInCustomize() {
    assertEquals(HomeNotePlacement.SLOT, homeNotePlacement(hasNote = true, freeSlotOnFirstPage = true, customizing = false))
    assertEquals(HomeNotePlacement.STRIP, homeNotePlacement(hasNote = true, freeSlotOnFirstPage = false, customizing = false))
    assertEquals(HomeNotePlacement.HIDDEN, homeNotePlacement(hasNote = true, freeSlotOnFirstPage = true, customizing = true))
    assertEquals(HomeNotePlacement.HIDDEN, homeNotePlacement(hasNote = false, freeSlotOnFirstPage = true, customizing = false))
  }

  @Test fun notesRoundTripThroughJson() {
    val notes = HomeNotes().add(note).add(note.copy(id = "l1", text = null, url = "https://x.org", title = null))
        .dismiss("n1", at(7, 19)).withLink("l1", "canceled")
    assertEquals(notes, HomeNotes.fromJson(notes.toJson()))
    assertEquals(HomeNotes(), HomeNotes.fromJson("garbage"))
  }

  private fun left(text: String, key: String, at: Long = at(7, 19, 30)) = HomeNote.local(text, at, key)!!

  @Test fun theNoteFromToolsReplacesTheEarlierOneAndLeavesPhoneNotesAlone() {
    val second = left("Dinner is in the fridge", "b")
    val notes = HomeNotes().add(note).replaceLocal(left("Dinner is in the oven", "a")).replaceLocal(second)
    assertEquals(listOf(note, second), notes.active)
    assertTrue(notes.gone.isEmpty())
    assertEquals(HomeNotes().add(note), notes.replaceLocal(null))
  }

  @Test fun savingAgainAfterADismissShowsTheNoteAgain() {
    val first = left("Dinner", "a")
    val dismissed = HomeNotes().replaceLocal(first).dismiss(first.id, at(7, 20))
    assertEquals(listOf(first), dismissed.undo(first.id).active)
    val again = left("Dinner", "b", at(7, 21))
    assertEquals(listOf(again), dismissed.replaceLocal(again).active)
    assertTrue("the dismissed one can't come back beside it", dismissed.replaceLocal(again).gone.isEmpty())
    assertEquals("cleared in Tools, Undo has nothing to bring back", HomeNotes(), dismissed.replaceLocal(null).undo(first.id))
  }

  @Test fun theNoteFromToolsNeverPushesAPhoneNoteOut() {
    var phones = HomeNotes()
    repeat(HomeNotes.MAX_GONE) { phones = phones.add(note.copy(id = "g$it")).dismiss("g$it", note.at) }
    repeat(HomeNotes.MAX_ACTIVE) { phones = phones.add(note.copy(id = "a$it", at = note.at + it)) }
    val mine = left("Dinner", "a")
    val both = phones.replaceLocal(mine)
    assertEquals(phones.active + mine, both.active)
    assertEquals(phones.active, both.dismiss(mine.id, at(7, 20)).active)
    assertEquals(phones.gone, both.dismiss(mine.id, at(7, 20)).gone.drop(1))
    val seventh = both.add(note.copy(id = "a6", at = at(7, 22)))
    assertEquals(listOf("a1", "a2", "a3", "a4", "a5", mine.id, "a6"), seventh.active.map { it.id })
  }

  @Test fun thePhoneIsNeverToldAboutTheNoteFromTools() {
    val mine = left("Dinner", "a")
    val notes = HomeNotes().add(note).replaceLocal(mine)
    assertEquals(listOf("n1" to "shown"), notes.recent())
    assertEquals(listOf("n1" to "shown"), notes.dismiss(mine.id, at(7, 20)).recent())
    assertNull("a phone can't name it either", SharePayloads.parse(org.json.JSONObject().put("type", "retract").put("id", mine.id)))
  }

  @Test fun theNoteFromToolsSaysItWasLeftHereAndClearsAtFourToo() {
    val mine = left("  Dinner\n", "a")
    assertEquals("Dinner", mine.text)
    assertEquals("Left here · 7:30 PM", HomeNoteTime.byline(mine, zone, use24 = false))
    assertEquals("Left here · 19:30", HomeNoteTime.byline(mine, zone, use24 = true))
    val notes = HomeNotes().replaceLocal(mine)
    assertEquals(notes, HomeNotes.fromJson(notes.toJson()))
    assertEquals(notes, notes.clearOvernight(at(8, 3, 59), zone))
    assertTrue(notes.clearOvernight(at(8, 4), zone).active.isEmpty())
  }

  @Test fun blankTextIsNoNoteAndLongTextIsCutWithoutHalfACharacter() {
    assertNull(HomeNote.local(" \n ", 0, "a"))
    val filler = "x".repeat(SharePayloads.MAX_TEXT - 1)
    assertEquals(filler + "y", left(filler + "yz", "a").text)
    assertEquals(filler, left(filler + "\uD83C\uDF72", "a").text)
  }
}
