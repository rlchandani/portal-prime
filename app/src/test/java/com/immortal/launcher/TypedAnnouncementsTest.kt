/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The typed announcements offered again under the field of "Type a message". */
class TypedAnnouncementsTest {
  @get:Rule val folder = TemporaryFolder()

  private var on = true
  private val warnings = mutableListOf<String>()
  private val file: File get() = File(folder.root, "no_backup/typed.json")

  /** A new one is a restart of the app: only the file is left. */
  private fun store(worker: Executor = Executor { it.run() }) =
      TypedAnnouncementStore({ file }, { on }, worker, { warnings += it })

  private fun typed(text: String) = DinnerMessage.custom(text)!!
  private fun afterRestart() = store().apply { refresh() }.state.value.messages

  @Test fun theNewestIsFirstAndASixthPushesTheOldestOut() {
    val store = store()
    for (n in 1..6) store.sent(typed("message $n"), guests = false)
    val expected = listOf("message 6", "message 5", "message 4", "message 3", "message 2")
    assertEquals(expected, store.state.value.messages)
    assertEquals(expected, afterRestart())
  }

  @Test fun aRepeatedTextIsThereOnceAsItWasTypedLast() {
    val store = store()
    for (text in listOf("pizza’s here", "Shoes on", "Pizza’s here")) store.sent(typed(text), guests = false)
    assertEquals(listOf("Pizza’s here", "Shoes on"), store.state.value.messages)
  }

  @Test fun presetsAndPingDoNotCount() {
    val store = store()
    store.sent(DinnerMessage.preset("dinner")!!, guests = false)
    store.sent(DinnerMessage.ping(), guests = false)
    assertTrue(store.state.value.messages.isEmpty())
    assertFalse(file.exists())
  }

  @Test fun aRemovedOneStaysAwayAndTheLastTakesTheFileWithIt() {
    val store = store()
    store.sent(typed("one"), guests = false)
    store.sent(typed("two"), guests = false)
    store.forget("one")
    assertEquals(listOf("two"), store.state.value.messages)
    assertEquals(listOf("two"), afterRestart())
    store.forget("two")
    assertTrue(store.state.value.messages.isEmpty())
    assertFalse(file.exists())
  }

  @Test fun guestsSeeNoneAndNothingTheyTypeIsKept() {
    val store = store()
    store.sent(typed("ours"), guests = false)
    store.sent(typed("theirs"), guests = true)
    assertEquals(listOf("ours"), store.state.value.messages)
    assertTrue(store.state.value.shown(guests = true).isEmpty())
    assertEquals(listOf("ours"), store.state.value.shown(guests = false))
  }

  @Test fun aDamagedRowCostsOnlyItself() {
    file.parentFile!!.mkdirs()
    file.writeText("""[{"t":"one"},7,{"t":""},{"x":1},{"t":"${"y".repeat(41)}"},{"t":"two"},{"t":"thr""")
    assertEquals(listOf("one", "two"), afterRestart())
    store().sent(typed("three"), guests = false)
    assertEquals(listOf("three", "one", "two"), afterRestart())
  }

  @Test fun aFileThatIsNoListIsAnEmptyOne() {
    file.parentFile!!.mkdirs()
    file.writeText("not json, secret words")
    assertTrue(afterRestart().isEmpty())
    assertTrue(warnings.isNotEmpty())
    assertFalse("What was typed is never logged", warnings.any { "secret" in it })
  }

  @Test fun aFailedReadSavesNothingAndTheNextCallReadsAgain() {
    store().sent(typed("one"), guests = false)
    var failures = 1
    val store = TypedAnnouncementStore({ if (failures-- > 0) throw IOException("busy") else file }, { on }, { it.run() }, { warnings += it })
    store.sent(typed("two"), guests = false)
    assertEquals(1, warnings.size)
    assertEquals(listOf("one"), afterRestart())
    store.sent(typed("three"), guests = false)
    assertEquals(listOf("three", "one"), store.state.value.messages)
    assertEquals(listOf("three", "one"), afterRestart())
  }

  @Test fun offKeepsNothingAndRemovesWhatWasThere() {
    on = false
    val store = store()
    store.refresh()
    store.sent(typed("one"), guests = false)
    assertEquals(TypedAgain.OFF, store.state.value)
    assertFalse(file.exists())

    on = true
    store.sent(typed("two"), guests = false)
    assertTrue(file.exists())
    on = false
    store.refresh()
    assertEquals(TypedAgain.OFF, store.state.value)
    assertFalse(file.exists())
    on = true
    assertTrue("Switched on again it starts empty", afterRestart().isEmpty())
  }

  @Test fun theFlagIsOffFromTheStart() {
    val portal = PrefsPortal()
    assertFalse(TypedAnnouncements.isOn(portal.context))
  }

  @Test fun theTextIsOnlyWhereNoBackupLooksAndGoesWithTheSwitch() {
    val portal = PrefsPortal(folder.root)
    val saved = File(folder.root, "no_backup/typed_announcements.json")
    TypedAnnouncements.setOn(portal.context, true)
    TypedAnnouncements.of(portal.context).sent(typed("Pizza"), guests = false)
    waitUntil { saved.exists() }
    assertTrue("Pizza" in saved.readText())
    assertEquals(setOf("enabled"), portal.prefs("immortal_typed_announcements").all.keys)
    TypedAnnouncements.setOn(portal.context, false)
    waitUntil { !saved.exists() }
  }

  private fun waitUntil(done: () -> Boolean) {
    val end = System.nanoTime() + 5_000_000_000L
    while (!done()) {
      assertTrue("Not done after 5 seconds", System.nanoTime() < end)
      Thread.sleep(5)
    }
  }

  @Test fun nothingTouchesTheDiskOnTheCallersThread() {
    val waiting = ArrayDeque<Runnable>()
    var asked = 0
    val store = TypedAnnouncementStore({ asked++; file }, { asked++; on }, { waiting.addLast(it) }, { warnings += it })
    store.refresh()
    store.sent(typed("one"), guests = false)
    store.forget("other")
    assertEquals(0, asked)
    while (waiting.isNotEmpty()) waiting.removeFirst().run()
    assertEquals(listOf("one"), store.state.value.messages)
  }

  @Test fun aTapPutsTheTextInTheFieldWithTheCursorBehindIt() {
    assertEquals(TextFieldValue("Pizza’s here", TextRange(12)), DinnerInput.filled("Pizza’s here"))
  }

  @Test fun typingInTheMiddleKeepsTheCursorAndStillStopsAtForty() {
    val middle = TextFieldValue("a\nb", TextRange(2))
    assertEquals(TextFieldValue("a b", TextRange(2)), DinnerInput.limit(middle))
    assertEquals(TextFieldValue("x".repeat(40), TextRange(40)), DinnerInput.limit(TextFieldValue("x".repeat(45), TextRange(45))))
  }

  @Test fun onTheMiniTurnedFieldAndChipsStandAboveTheKeyboard() {
    val bottom = TypedAgainLayout.chipsBottom(largestRowDp = 83)
    assertTrue("$bottom dp", bottom <= KeyboardCard.maxDp(740))
    assertTrue(TypedAgainLayout.tight(on = true, LayoutClass.COMPACT_LANDSCAPE))
    assertFalse(TypedAgainLayout.tight(on = true, LayoutClass.COMPACT_PORTRAIT))
    assertFalse(TypedAgainLayout.tight(on = true, LayoutClass.LARGE))
    assertFalse("Off looks as before", TypedAgainLayout.tight(on = false, LayoutClass.COMPACT_LANDSCAPE))
  }
}
