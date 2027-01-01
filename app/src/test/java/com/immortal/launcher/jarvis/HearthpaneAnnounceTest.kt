/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis

import com.immortal.launcher.DinnerBook
import com.immortal.launcher.DinnerCall
import com.immortal.launcher.DinnerKind
import com.immortal.launcher.DinnerMessage
import com.immortal.launcher.DinnerPeer
import com.immortal.launcher.DinnerRow
import com.immortal.launcher.DinnerSend
import com.immortal.launcher.DinnerStatus
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `hearthpane.announce`: message shaping, room resolution and honest replies. */
class HearthpaneAnnounceTest {
  private var ready = true
  private var self: String? = "fa"
  private var peers = listOf(DinnerPeer("fa", "Family Area", 1, null, null), DinnerPeer("lr", "Living Area", 1, false, true),
      DinnerPeer("kt", "Kitchen", 1, true, true), DinnerPeer("of", "Office", 1, null, false))
  private val sent = mutableListOf<Pair<DinnerMessage, List<String>?>>()
  private var hellos = 0
  private var sendWorks = true
  /** What each room answers; a room not named here chimes and says it. SENDING = still silent when the wait ends. */
  private var answers = mapOf<String, DinnerStatus>()
  private var busWorks = true
  private var canWait = true
  private var waitFails = false
  private val waited = mutableListOf<String>()
  private val waits = mutableListOf<Long>()
  private var elapsed = 0L
  private var now = 1_000L
  private var notWaitedFor = setOf<String>()
  private var last: DinnerSend? = null
  private val tool = HearthpaneAnnounce({ ready }, { self }, { "Family Area" }, { peers },
      send = { m, r -> sent += m to r; if (sendWorks) sending(m, r).also { last = it } else null },
      await = { id, lost, maxMs -> waited += id; waits += maxMs; notWaitedFor = lost; check(!waitFails); if (canWait) last?.let(::answered) else null },
      nowMs = { now }, elapsedMs = { elapsed }, hello = { hellos++ })

  /** As DinnerCall.sendFromPortal returns it: one row per known room, not answered yet (or refused by the bus). */
  private fun sending(m: DinnerMessage, rooms: List<String>?) = DinnerSend("s1", m, "Family Area", false, 0,
      peers.filter { it.id != self && (rooms == null || it.id in rooms) }
          .map { DinnerRow(it.id, it.name, if (busWorks) DinnerStatus.SENDING else DinnerStatus.NOT_SET_UP) })

  private fun answered(send: DinnerSend) =
      send.copy(rows = send.rows.map { it.copy(status = answers[it.roomId] ?: DinnerStatus.SPOKEN) })

  private fun call(vararg kv: Pair<String, Any>) = tool.invoke(JSONObject().apply { kv.forEach { (k, v) -> put(k, v) } }.toString())

  @Test fun dinnersReadyGoesToEveryOtherRoomAsThePreset() {
    val r = call("message" to "Dinner's ready!")
    assertTrue(r.toString(), r.getBoolean("ok"))
    val (m, rooms) = sent.single()
    assertEquals(DinnerKind.PRESET, m.kind)
    assertEquals("dinner", m.presetId)
    assertNull(rooms)
    assertEquals(3, r.getJSONArray("rooms").length())
    assertTrue(r.getString("message"), r.getString("message").startsWith("Announced to 3 rooms"))
    assertTrue(r.getBoolean("delivered"))
    assertEquals(listOf("s1"), waited)
  }

  @Test fun aRoomThatDidNotAnswerIsNamed() {
    answers = mapOf("of" to DinnerStatus.NO_ANSWER)
    val r = call("message" to "Dinner's ready")
    assertTrue(r.getBoolean("ok"))
    assertFalse(r.getBoolean("delivered"))
    assertEquals("Shown in the Living Area and the Kitchen. The Office didn't answer.", r.getString("message"))
    assertEquals("""["Living Area","Kitchen"]""", r.getJSONArray("rooms").toString())
  }

  @Test fun aRoomStillSilentWhenTheWaitEndsDidNotAnswer() {
    answers = mapOf("kt" to DinnerStatus.SENDING, "of" to DinnerStatus.NO_ANSWER)
    assertEquals("Shown in the Living Area. The Kitchen and the Office didn't answer.", call("message" to "hi").getString("message"))
  }

  @Test fun nobodyAnsweringIsSentButNotDelivered() {
    answers = listOf("lr", "kt", "of").associateWith { DinnerStatus.NO_ANSWER }
    val all = call("message" to "Dinner's ready")
    assertTrue(all.getBoolean("ok"))
    assertFalse(all.getBoolean("delivered"))
    assertEquals("Sent, but no room answered.", all.getString("message"))
    val one = call("message" to "Dinner's ready", "room" to "Office")
    assertTrue(one.getBoolean("ok"))
    assertFalse(one.getBoolean("delivered"))
    assertEquals("Sent, but the Office didn't answer.", one.getString("message"))
  }

  /** A repeat gets a new send id, so every room that got the first would play it twice. */
  @Test fun afterASendItIsNeverOkFalseUnlessEveryRoomIsOff() {
    val ids = listOf("lr", "kt", "of")
    val outcomes = DinnerStatus.values().filter { it != DinnerStatus.NOT_SET_UP }
    for (a in outcomes) for (b in outcomes) for (c in outcomes) {
      answers = ids.zip(listOf(a, b, c)).toMap()
      val r = call("message" to "hi")
      assertFalse("$answers $r", r.has("error"))
      assertEquals("$answers $r", answers.values.any { it != DinnerStatus.BLOCKED }, r.getBoolean("ok"))
    }
    waitFails = true
    val r = call("message" to "hi")
    assertTrue(r.toString(), r.getBoolean("ok"))
  }

  @Test fun theFreshAnswerCountsNotTheRememberedOne() {
    // Remembered: the Kitchen quiet, the Office off. Now it's the Living Area that is quiet, and the others are normal.
    answers = mapOf("lr" to DinnerStatus.QUIET)
    val msg = call("message" to "Dinner's ready").getString("message")
    assertTrue(msg, msg.startsWith("Announced to 3 rooms"))
    assertTrue(msg, msg.contains("Quiet hours in Living Area:"))
    assertFalse(msg, msg.contains("turned announcements off"))
  }

  @Test fun aRoomThatShowedItWithoutSoundIsSaid() {
    answers = mapOf("lr" to DinnerStatus.SHOWN)
    val msg = call("message" to "Dinner's ready").getString("message")
    assertTrue(msg, msg.startsWith("Announced to 3 rooms"))
    assertTrue(msg, msg.contains("Shown without sound in the Living Area."))
    assertFalse(msg, msg.contains("Quiet hours"))
  }

  @Test fun aRoomWithAnnouncementsOffIsNotCountedAsReached() {
    answers = mapOf("of" to DinnerStatus.BLOCKED)
    val r = call("message" to "Dinner's ready")
    assertTrue(r.getBoolean("ok"))
    assertEquals("Shown in the Living Area and the Kitchen. Office turned announcements off, so it won't show there.",
        r.getString("message"))
    assertEquals(2, r.getJSONArray("rooms").length())
    val one = call("message" to "Dinner's ready", "room" to "Office")
    assertFalse(one.getBoolean("ok"))
    assertEquals("Office turned announcements off, so it won't show there.", one.getString("message"))
  }

  @Test fun offAndSilentRoomsAreBothSaid() {
    answers = mapOf("lr" to DinnerStatus.NO_ANSWER, "kt" to DinnerStatus.NO_ANSWER, "of" to DinnerStatus.BLOCKED)
    val r = call("message" to "hi")
    assertTrue(r.getBoolean("ok"))
    assertFalse(r.getBoolean("delivered"))
    assertEquals("Sent, but the Living Area and the Kitchen didn't answer. Office turned announcements off, so it won't show there.",
        r.getString("message"))
  }

  @Test fun aSendTheBusRefusedSaysNotSetUpWithoutWaiting() {
    busWorks = false
    val r = call("message" to "Dinner's ready")
    assertFalse(r.getBoolean("ok"))
    assertTrue(r.getString("message").contains("aren't set up"))
    assertTrue(waited.isEmpty())
  }

  @Test fun notBeingAbleToWaitClaimsNothing() {
    canWait = false
    val r = call("message" to "Dinner's ready")
    assertTrue(r.getBoolean("ok"))
    assertEquals("Sent, but I can't tell which rooms got it.", r.getString("message"))
    assertFalse(r.has("rooms"))
  }

  @Test(timeout = 20_000) fun theWaitEndsWithTheLastAnswer() {
    val book = MutableStateFlow(DinnerBook().start(sending(DinnerMessage.ping(), listOf("lr", "kt"))))
    val rooms = thread {
      Thread.sleep(30); book.update { it.ack("s1", "lr", "Living Area", DinnerStatus.SPOKEN) }
      Thread.sleep(30); book.update { it.ack("s1", "kt", "Kitchen", DinnerStatus.QUIET) }
    }
    // Far longer than the test may take: only the answers can end this wait.
    val result = AnnounceAnswers.await(book, "s1", onMain = false, maxMs = 600_000)
    rooms.join()
    assertEquals(listOf(DinnerStatus.SPOKEN, DinnerStatus.QUIET), result!!.rows.map { it.status })
  }

  @Test(timeout = 20_000) fun theWaitEndsWhenTheAnswerWindowCloses() {
    val book = MutableStateFlow(DinnerBook().start(sending(DinnerMessage.ping(), listOf("lr"))))
    thread { Thread.sleep(30); book.update { it.timeout("s1") } }
    val result = AnnounceAnswers.await(book, "s1", onMain = false, maxMs = 600_000)
    assertEquals(DinnerStatus.NO_ANSWER, result!!.rows.single().status)
  }

  @Test(timeout = 20_000) fun theWaitHasItsOwnLimitAndNeverHoldsTheMainThread() {
    val book = MutableStateFlow(DinnerBook().start(sending(DinnerMessage.ping(), listOf("lr"))))
    assertEquals(DinnerStatus.SENDING, AnnounceAnswers.await(book, "s1", onMain = false, maxMs = 40)!!.rows.single().status)
    assertNull(AnnounceAnswers.await(book, "s1", onMain = true, maxMs = 600_000))
    assertTrue(AnnounceAnswers.MAX_WAIT_MS > DinnerCall.ANSWER_WINDOW_MS)
    assertTrue(AnnounceAnswers.MAX_WAIT_MS < 3_500)
  }

  @Test fun aSlowStartShortensTheWaitAndThenStopsTheSend() {
    call("message" to "hi")
    elapsed = 2_000; call("message" to "hi")
    elapsed = 4_499; call("message" to "hi")
    assertEquals(listOf(3_300L, 2_500L, 1L), waits)
    assertEquals(3, sent.size)
    for (late in listOf(4_500L, 5_100L)) {
      elapsed = late
      val r = call("message" to "hi")
      assertFalse(r.getBoolean("ok"))
      assertEquals("Not sent, still starting.", r.getString("message"))
    }
    assertEquals(3, sent.size)
  }

  @Test fun aWaitCutShortSaysItCannotTellYet() {
    elapsed = 4_499
    answers = mapOf("of" to DinnerStatus.SENDING)
    val one = call("message" to "hi", "room" to "Office")
    assertTrue(one.getBoolean("ok"))
    assertFalse(one.getBoolean("delivered"))
    assertEquals("Sent, but I can't tell yet whether the Office got it.", one.getString("message"))
    val some = call("message" to "hi")
    assertFalse(some.getBoolean("delivered"))
    assertEquals("Shown in the Living Area and the Kitchen. I can't tell yet whether the Office got it.", some.getString("message"))
    answers = listOf("lr", "kt", "of").associateWith { DinnerStatus.SENDING }
    assertEquals("Sent, but I can't tell yet whether the Living Area, the Kitchen and the Office got it.",
        call("message" to "hi").getString("message"))
    now = 30L * 24 * 60 * 60 * 1000 // every room unheard of for a week, so none is named
    val none = call("message" to "hi")
    assertTrue(none.getBoolean("ok"))
    assertFalse(none.getBoolean("delivered"))
    assertEquals("Sent, but I can't tell yet which rooms got it.", none.getString("message"))
  }

  @Test fun aWaitAsLongAsTheAnswerWindowStillSaysDidNotAnswer() {
    answers = mapOf("of" to DinnerStatus.SENDING)
    for (e in listOf(0L, 4_500 - DinnerCall.ANSWER_WINDOW_MS)) {
      elapsed = e
      assertEquals("Sent, but the Office didn't answer.", call("message" to "hi", "room" to "Office").getString("message"))
    }
  }

  @Test fun theCallsClockIncludesTheWaitForTheLauncherToStart() {
    var nanos = 7_000_000_000L
    val clock = ToolCallClock { nanos }
    val seen = clock.timed(prepare = { nanos += 1_800_000_000L }) { nanos += 200_000_000L; clock.elapsedMs() }
    assertEquals(2_000L, seen)
    assertEquals(0L, clock.elapsedMs())
  }

  private val week = 7 * 24 * 60 * 60 * 1000L
  /** Everyone heard from just now, except the Office: a week and a moment ago. */
  private fun officeLongGone() {
    now = 2 * week
    peers = peers.map { it.copy(seenMs = if (it.id == "of") now - week - 1 else now) }
  }

  @Test fun aRoomSilentForAWeekStillGetsItButIsNeitherWaitedForNorNamed() {
    officeLongGone()
    answers = mapOf("of" to DinnerStatus.SENDING)
    val r = call("message" to "Dinner's ready")
    assertNull(sent.single().second) // every room, the Office too
    assertEquals(setOf("of"), notWaitedFor)
    assertEquals("Announced to 2 rooms: ${sent.single().first.text}.", r.getString("message"))
    assertTrue(r.getBoolean("delivered"))
    // Back again and quick enough: it counts like any other.
    answers = emptyMap()
    assertTrue(call("message" to "Dinner's ready").getString("message").startsWith("Announced to 3 rooms"))
  }

  @Test fun aRoomSilentForAWeekIsWaitedForAndNamedWhenAskedFor() {
    officeLongGone()
    answers = mapOf("of" to DinnerStatus.NO_ANSWER)
    val r = call("message" to "Dinner's ready", "room" to "Office")
    assertTrue(notWaitedFor.isEmpty())
    assertEquals("Sent, but the Office didn't answer.", r.getString("message"))
  }

  @Test fun aRoomHeardFromWithinTheWeekIsWaitedFor() {
    now = 2 * week
    peers = peers.map { it.copy(seenMs = now - week) }
    call("message" to "Dinner's ready")
    assertTrue(notWaitedFor.isEmpty())
  }

  @Test(timeout = 20_000) fun theWaitSkipsLostRoomsOnlyOnceTheOthersAnswered() {
    val book = MutableStateFlow(DinnerBook().start(sending(DinnerMessage.ping(), listOf("lr", "of"))))
    thread { Thread.sleep(30); book.update { it.ack("s1", "lr", "Living Area", DinnerStatus.SPOKEN) } }
    val result = AnnounceAnswers.await(book, "s1", onMain = false, maxMs = 600_000, lost = setOf("of"))
    assertEquals(listOf(DinnerStatus.SPOKEN, DinnerStatus.SENDING), result!!.rows.map { it.status })
    // Only lost rooms: there is nobody else to go by, so they are waited for.
    assertFalse(AnnounceAnswers.settled(sending(DinnerMessage.ping(), listOf("of")), lost = setOf("of")))
  }

  @Test fun quietAndOffRoomsAreNamedInTheReply() {
    answers = mapOf("kt" to DinnerStatus.QUIET, "of" to DinnerStatus.BLOCKED)
    val msg = call("message" to "dinner is ready", "room" to "everyone").getString("message")
    assertTrue(msg, msg.contains("Quiet hours in Kitchen"))
    assertTrue(msg, msg.contains("Office turned announcements off"))
    assertEquals("dinner", sent.single().first.presetId)
  }

  @Test fun otherWordsAreCustomTextToOneNamedRoom() {
    val r = call("message" to "The movie is starting", "room" to "the living area")
    assertTrue(r.getBoolean("ok"))
    val (m, rooms) = sent.single()
    assertEquals(DinnerKind.CUSTOM, m.kind)
    assertEquals("The movie is starting", m.text)
    assertEquals(listOf("lr"), rooms)
    assertTrue(r.getString("message").startsWith("Announced to the Living Area"))
  }

  @Test fun anUnknownRoomAsksWhichAndSendsNothing() {
    val r = call("message" to "hi", "room" to "garage")
    assertTrue(r.getBoolean("needs_room"))
    assertTrue(r.getString("message"), r.getString("message").contains("Living Area, Kitchen, Office, every room"))
    assertTrue(sent.isEmpty())
    assertEquals(1, hellos)
  }

  @Test fun thisRoomIsNotATarget() {
    assertFalse(call("message" to "hi", "room" to "Family Area").getBoolean("ok"))
    assertTrue(sent.isEmpty())
  }

  @Test fun tooLongOrMissingTextIsRefused() {
    assertTrue(call("message" to "x".repeat(DinnerMessage.MAX_CUSTOM + 1)).getString("error").contains("too long"))
    assertTrue(call("room" to "Kitchen").getString("error").contains("message is required"))
    assertTrue(tool.invoke("not json").has("error"))
    assertTrue(sent.isEmpty())
  }

  @Test fun notSetUpOrNobodyHeardSaysSo() {
    ready = false
    assertTrue(call("message" to "hi").getString("message").contains("aren't set up"))
    ready = true; self = null
    assertTrue(call("message" to "hi").getString("message").contains("aren't set up"))
    self = "fa"; peers = peers.take(1)
    assertTrue(call("message" to "hi").getString("message").contains("No other Portals"))
    assertEquals(1, hellos)
    peers = listOf(DinnerPeer("lr", "Living Area", 1, null, null)); sendWorks = false
    assertTrue(call("message" to "hi").getString("message").contains("aren't set up"))
  }

  @Test fun messagePresetMatchingIgnoresPunctuationAndCurlyQuotes() {
    assertEquals("dinner", HearthpaneAnnounce.messageFor("Dinner’s ready")!!.presetId)
    assertEquals("bed", HearthpaneAnnounce.messageFor("Bedtime.")!!.presetId)
    assertEquals("bed", HearthpaneAnnounce.messageFor("time for bed")!!.presetId)
    assertEquals("Leaving in 5", HearthpaneAnnounce.messageFor("Leaving in 5!")!!.text)
  }
}
