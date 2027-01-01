package com.immortal.launcher

import com.immortal.launcher.IntercomAskBook.Status
import com.immortal.launcher.IntercomAskWire.Answer.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The asking Portal's side: one request at a time, a minute to answer, every outcome shown. */
class IntercomAskBookTest {
  private val t0 = 1_800_000_000_000L
  private val living = IntercomAskBook.Peer("living-id", "Living Area", "192.168.4.71")

  @Test fun askingCountsDownAndCancelsItselfAfterAMinute() {
    val asking = IntercomAskBook.start(living, sid = "a1b2c3d4e5f60718", nowMs = t0)
    assertTrue(asking is Status.Asking)
    assertEquals(60, IntercomAskBook.secondsLeft(asking, t0))
    assertEquals(52, IntercomAskBook.secondsLeft(asking, t0 + 8_000))
    assertEquals(asking, IntercomAskBook.tick(asking, t0 + 59_999))
    assertEquals(Status.NoAnswer(living), IntercomAskBook.tick(asking, t0 + 60_000))
  }

  @Test fun theOtherRoomsAnswerDecidesTheOutcome() {
    val asking = IntercomAskBook.start(living, "a1b2c3d4e5f60718", t0)
    val sid = "a1b2c3d4e5f60718"
    assertTrue((IntercomAskBook.onAnswer(asking, sid, Kind.SEEN, t0 + 1_000) as Status.Asking).seen)
    assertEquals(Status.Connecting(living, sid), IntercomAskBook.onAnswer(asking, sid, Kind.ALLOW, t0 + 5_000))
    assertEquals(Status.Declined(living), IntercomAskBook.onAnswer(asking, sid, Kind.DECLINE, t0 + 5_000))
    assertEquals(Status.Busy(living), IntercomAskBook.onAnswer(asking, sid, Kind.BUSY, t0 + 5_000))
    assertEquals(Status.NoMic(living), IntercomAskBook.onAnswer(asking, sid, Kind.NO_MIC, t0 + 5_000))
  }

  @Test fun aStaleOrForeignAnswerChangesNothing() {
    val asking = IntercomAskBook.start(living, "a1b2c3d4e5f60718", t0)
    assertEquals(asking, IntercomAskBook.onAnswer(asking, "ffffffffffffffff", Kind.ALLOW, t0 + 1_000))
    // An Allow that arrives after the minute is too late: the request already cancelled itself.
    assertEquals(Status.NoAnswer(living), IntercomAskBook.onAnswer(asking, "a1b2c3d4e5f60718", Kind.ALLOW, t0 + 61_000))
    assertEquals(Status.Idle, IntercomAskBook.onAnswer(Status.Idle, "a1b2c3d4e5f60718", Kind.ALLOW, t0))
  }

  @Test fun theRequestIdTheOtherSideMustEchoIsKept() {
    val asking = IntercomAskBook.start(living, "a1b2c3d4e5f60718", t0)
    assertEquals("a1b2c3d4e5f60718", IntercomAskBook.sid(asking))
    assertNull(IntercomAskBook.sid(Status.Declined(living)))
  }

  @Test fun listeningTakenAwayByAnotherScreenLeavesItsReason() {
    val sid = "a1b2c3d4e5f60718"
    val stopped = Status.Ended(living, IntercomNight.LISTENING_STOPPED)
    val listening = Status.Listening(living, sid, t0)
    assertEquals(stopped, IntercomAskBook.left(listening))
    assertEquals(stopped, IntercomAskBook.left(Status.Connecting(living, sid)))
    assertEquals(Status.Idle, IntercomAskBook.left(IntercomAskBook.start(living, sid, t0)))
    assertEquals(IntercomNight.LISTENING_STOPPED, IntercomAskBook.detail(stopped, t0))
  }

  @Test fun oneAllowIsGoodForTwoHours() {
    val twoHours = 2 * 60 * 60_000L
    assertEquals(twoHours, IntercomListening.LIMIT_MS)
    assertFalse("the listening room speaks first", IntercomAskBook.overTime(t0, t0 + twoHours, IntercomAskBook.ON_AIR_LIMIT_MS))
    assertTrue("the microphone closes even if it doesn't", IntercomAskBook.overTime(t0, t0 + twoHours + 60_000L, IntercomAskBook.ON_AIR_LIMIT_MS))
  }

  /** The engine needs a running Android; that both sides look at the limit is read from the source. */
  @Test fun theBannerNamesWhoIsReallyListening() {
    val names = mapOf("hall-id" to "Hall", "attic-id" to "Attic")
    fun who(vararg ids: String) = IntercomAskBook.listening(ids.toSet(), "living-id", "Living Area", names::get)
    assertEquals("about to connect", listOf("Living Area"), who())
    assertEquals(listOf("Living Area"), who("living-id"))
    assertEquals(listOf("Living Area", "Hall"), who("hall-id", "living-id"))
    assertEquals("the one that asked has gone", listOf("Hall"), who("hall-id"))
    assertEquals(listOf("Living Area", "Attic", "Another Portal"), who("attic-id", "living-id", "new-id"))
  }

  @Test fun aNameFromTheNetworkIsCleaned() {
    fun who(name: String) = IntercomAskBook.listening(setOf("x-id"), "living-id", "Living Area") { name }
    assertEquals(listOf("Den two"), who("Den\n\u202E two"))
    assertEquals(listOf("Another Portal"), who("\u0000 "))
    assertEquals(DinnerWire.MAX_NAME, who("x".repeat(500)).single().length)
  }

  @Test fun theRoomThatAllowedItKeepsTheLimitToo() {
    val source = listOf("src/main/java", "app/src/main/java").map { java.io.File(it, "com/immortal/launcher/IntercomAsk.kt") }
        .first { it.exists() }.readText()
    fun body(name: String) = source.substringAfter("private fun $name(").substringBefore("\n  }\n")

    assertTrue("ON_AIR_LIMIT_MS" in body("watchOnAir") && "if (overTime ||" in body("watchOnAir"))
  }

  @Test fun anAllowForAQuestionNoLongerOpenIsTurnedOffAgain() {
    val sid = "a1b2c3d4e5f60718"
    assertTrue("we left", IntercomAskBook.allowedTooLate(Status.Idle, sid, Kind.ALLOW))
    assertTrue("another question since", IntercomAskBook.allowedTooLate(IntercomAskBook.start(living, "ffffffffffffffff", t0), sid, Kind.ALLOW))
    assertFalse(IntercomAskBook.allowedTooLate(IntercomAskBook.start(living, sid, t0), sid, Kind.ALLOW))
    assertFalse("a repeated answer", IntercomAskBook.allowedTooLate(Status.Listening(living, sid, t0), sid, Kind.ALLOW))
    assertFalse("nothing was opened", IntercomAskBook.allowedTooLate(Status.Idle, sid, Kind.DECLINE))
  }

  @Test fun theRowLinesMatchTheApprovedMock() {
    val asking = IntercomAskBook.start(living, "a1b2c3d4e5f60718", t0)
    assertEquals("Asking Living Area…", IntercomAskBook.title(asking))
    assertEquals("Waiting for someone to allow", IntercomAskBook.detail(asking, t0))
    assertEquals("No answer · request cancelled after 1 minute", IntercomAskBook.detail(Status.NoAnswer(living), t0))
    assertEquals("Living Area declined", IntercomAskBook.detail(Status.Declined(living), t0))
    assertEquals("true for a call there as well", "Living Area can't be listened to right now", IntercomAskBook.detail(Status.Busy(living), t0))
    assertEquals("Listening · 3:12", IntercomAskBook.detail(Status.Listening(living, "a1b2c3d4e5f60718", t0), t0 + 192_000))
  }
}
