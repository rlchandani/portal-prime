/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Several notes on Home: which is in front, and which one the sheet shows. */
class HomeNoteDeckTest {
  private fun note(id: String, at: Long): HomeNote = HomeNote(id, "Phone", at, text = "Text of $id")
  private val old: HomeNote = note("old", 1_000)
  private val middle: HomeNote = note("middle", 2_000)
  private val new: HomeNote = note("new", 3_000)
  private val three: HomeNotes = HomeNotes().add(middle).add(new).add(old)

  private fun deck(notes: HomeNotes, pick: HomeNotePick = HomeNotePick()): HomeNoteDeck =
      HomeNoteDeck.of(notes.active, pick, guestsHide = false)

  /** Goes on [times] notes from the newest one. */
  private fun turned(times: Int, notes: HomeNotes = three): HomeNoteDeck {
    var seen: HomeNoteDeck = deck(notes)
    repeat(times) { seen = deck(notes, seen.next()) }
    return seen
  }

  @Test fun newestFirstAndNextStartsAgainAfterTheLast() {
    assertEquals(listOf(new, middle, old, new), (0..3).map { turned(it).front })
    assertEquals(listOf("1 of 3", "2 of 3", "3 of 3", "1 of 3"), (0..3).map { turned(it).position })
  }

  @Test fun oneNoteHasNoCountAndNoNext() {
    val one = deck(HomeNotes().add(old))
    assertEquals(old, one.front)
    assertNull(one.position)
    assertFalse(one.hasMore)
    assertEquals(old, deck(HomeNotes().add(old), one.next()).front)
    assertNull(deck(HomeNotes()).front)
  }

  @Test fun dismissTakesTheNoteThatIsSeenAndShowsTheNextOne() {
    val left = three.dismiss("middle", 5_000)
    val after = deck(left, turned(1).without("middle"))
    assertEquals(old, after.front)
    assertEquals("2 of 2", after.position)
    assertEquals("the last one's next is the first", new, deck(three.dismiss("old", 5_000), turned(2).without("old")).front)
  }

  @Test fun dismissingANoteBehindTheFrontOneLeavesTheFrontOne() {
    assertEquals(middle, deck(three.dismiss("new", 5_000), turned(1).without("new")).front)
  }

  @Test fun undoBringsThatSameNoteBackInFront() {
    val left = three.dismiss("middle", 5_000)
    val after = deck(left, turned(1).without("middle"))
    val back = deck(left.undo("middle"), after.putBack("middle"))
    assertEquals(middle, back.front)
    assertEquals("2 of 3", back.position)
  }

  @Test fun aNoteTheOtherPortalPutsBackComesInFront() {
    val left = three.dismiss("middle", 5_000)
    assertEquals(middle, deck(left.undo("middle"), turned(1).without("middle")).front)
  }

  @Test fun aNewNoteComesToTheFrontAndTheOthersFollow() {
    val pick = turned(1).next()
    val four = three.add(note("latest", 4_000))
    val arrived = deck(four, pick)
    assertEquals("latest", arrived.front?.id)
    assertEquals("1 of 4", arrived.position)
    assertEquals(new, deck(four, arrived.next()).front)
  }

  @Test fun aNoteTakenBackOnThePhoneLeavesTheNewestInFront() {
    assertEquals(new, deck(three.retract("old", 5_000), turned(1).next()).front)
  }

  private val shared = WhosThereHomeView()
  private fun personal(id: String): WhosThereHomeView = WhosThereHomeView(personal = true, people = listOf(id to null))
  private fun read(note: HomeNote, home: WhosThereHomeView = shared): HomeNoteReading =
      HomeNoteReading(note.id, HomeNoteReading.audience(home))
  private fun sheet(reading: HomeNoteReading?, deck: HomeNoteDeck, placement: HomeNotePlacement = HomeNotePlacement.SLOT,
      home: WhosThereHomeView = shared): HomeNote? = HomeNoteReading.shown(reading, deck, placement, home)

  @Test fun theSheetStaysOnItsNoteWhenANewOneArrives() {
    val arrived = deck(three.add(note("latest", 4_000)), turned(1).next())
    assertEquals(middle, sheet(read(middle), arrived))
    assertNull(sheet(null, arrived))
  }

  @Test fun aNoteThatLeavesHomeClosesItsSheet() {
    assertNull(sheet(read(old), deck(three.retract("old", 5_000))))
    assertNull(sheet(read(old), deck(three.clearOvernight(200_000_000, ZoneId.of("UTC")))))
  }

  @Test fun guestsCloseTheSheetAndSeeNoNote() {
    val hidden = HomeNoteDeck.of(three.active, turned(1).next(), guestsHide = true)
    assertEquals(HomeNoteDeck(), hidden)
    val placement = homeNotePlacement(hidden.front != null, freeSlotOnFirstPage = true, customizing = false)
    assertNull(sheet(read(old), hidden, placement))
    assertNull("Customize", sheet(read(old), deck(three), HomeNotePlacement.HIDDEN))
  }

  @Test fun aPersonalHomeClosesTheSheet() {
    HomeNotePlacement.entries.forEach { assertNull("$it", sheet(read(old), deck(three), it, personal("a"))) }
    val onA = read(old, personal("a"))
    assertNull("the card is not on a personal Home", sheet(onA, deck(three), HomeNotePlacement.SLOT, personal("a")))
    assertEquals("the strip is", old, sheet(onA, deck(three), HomeNotePlacement.STRIP, personal("a")))
    assertNull(sheet(onA, deck(three), HomeNotePlacement.STRIP, personal("b")))
    assertNull(sheet(onA, deck(three), HomeNotePlacement.STRIP, shared))
  }

  @Test fun somebodyNearTheSharedHomeDoesNotCloseIt() {
    assertEquals(old, sheet(read(old), deck(three), home = shared.copy(names = listOf("A"), othersNear = true)))
  }

  @Test fun theSheetHasAllOfALink() {
    val link = HomeNote("l", "Phone", 1_000, url = "https://example.org", title = "Recipe")
    assertEquals("Recipe", link.summary)
    assertEquals("Recipe\nhttps://example.org", link.whole)
    assertEquals("https://example.org", link.copy(title = null).whole)
    assertEquals("Text of old", old.whole)
  }

  /** One and three notes have the same budget: Next is in the header, beside Dismiss. */
  @Test fun theSmallPortalsCardAlwaysHasRoomForTheText() {
    fun lines(card: Int, font: Float): Pair<Int, Int> =
        HomeNoteCompact.textLines(card, font, link = false) to HomeNoteCompact.textLines(card, font, link = true)
    assertEquals("turned", 2 to 1, lines(190, 1f))
    assertEquals("turned, large text", 1 to 1, lines(190, 1.3f))
    assertEquals("upright", 4 to 3, lines(240, 1f))
    assertEquals("upright, large text", 3 to 2, lines(240, 1.3f))
  }

  @Test fun onTheSmallPortalNextSharesARowWithDismiss() {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher")).first { it.exists() }
    val card = File(root, "ShareHomeNotes.kt").readText().substringAfter("private fun HomeNoteCompactCard(").substringBefore("\n}\n")
    val header = card.substringAfter("Row(").substringBefore("Text(note.shortSummary")
    assertEquals(1, Regex("NextButton\\(").findAll(card).count())
    assertEquals(1, Regex("NextButton\\(").findAll(header).count())
    assertEquals(1, Regex("DismissButton ").findAll(header).count())
  }

  /** Large text leaves one line on the turned small Portal, where 20 letters of the long line were in sight. */
  @Test fun onTheSmallPortalTheMemoLineIsShort() {
    val memo = HomeNote.memo(1L, "k")
    assertEquals("A voice memo is waiting", memo.summary)
    assertEquals("Voice memo waiting", memo.shortSummary)
    val written = HomeNote.local("Dinner at six", 1L, "k")!!
    assertEquals(written.summary, written.shortSummary)
  }
}
