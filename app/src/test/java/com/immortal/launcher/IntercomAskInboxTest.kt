package com.immortal.launcher

import com.immortal.launcher.IntercomAskInbox.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

/** The asked Portal: show one request at a time, only from the room that really sent it. */
class IntercomAskInboxTest {
  private val req = IntercomAskWire.Request("a1b2c3d4e5f60718", from = "family-id", fromName = "Family Area", to = "living-id")

  @Test fun aRequestForThisPortalFromItsRealSenderIsShown() {
    assertEquals(Decision.SHOW, IntercomAskInbox.decide(req, signedFrom = "family-id", selfId = "living-id",
        showingSid = null, onAirSid = null, micBusy = false, micAllowed = true))
  }

  @Test fun otherRoomsAndSpoofedSendersAreIgnored() {
    assertEquals(Decision.IGNORE, IntercomAskInbox.decide(req, "family-id", selfId = "office-id", null, null, false, true))
    assertEquals(Decision.IGNORE, IntercomAskInbox.decide(req, signedFrom = "office-id", selfId = "living-id", null, null, false, true))
  }

  @Test fun aRetryOfTheRequestOnScreenOnlyReconfirmsIt() {
    assertEquals(Decision.DUPLICATE, IntercomAskInbox.decide(req, "family-id", "living-id",
        showingSid = req.sid, onAirSid = null, micBusy = false, micAllowed = true))
  }

  @Test fun aRoomInACallIsNotAsked() {
    fun asked(claimed: Boolean = false, ourCall: Boolean = false, otherCall: Boolean = false) =
        IntercomAskInbox.decide(req, "family-id", "living-id", null, null, IntercomAskInbox.busy(claimed, ourCall, otherCall), micAllowed = true)
    assertEquals("ours, ringing or running", Decision.BUSY, asked(ourCall = true))
    assertEquals("another app's", Decision.BUSY, asked(otherCall = true))
    assertEquals(Decision.BUSY, asked(claimed = true))
    assertEquals(Decision.SHOW, asked())
  }

  /** A tap on Allow, and what came of it. */
  private fun tap(busy: Boolean = false, ready: Boolean = true): List<String> {
    val log = mutableListOf<String>()
    IntercomAskInbox.tapped({ IntercomAskInbox.allow(busy, ready, { log += "$it" }, { log += "microphone" }) }, { log += "Home" }, { log += "close" })
    return log
  }

  @Test fun anAllowThatCannotBeGrantedLeavesTheCallInFront() {
    assertEquals(listOf("microphone", "Home", "close"), tap())
    assertEquals("a call began after the sheet opened", listOf("BUSY", "close"), tap(busy = true))
    assertEquals(listOf("BUSY", "close"), tap(busy = true, ready = false))
    assertEquals(listOf("NO_MIC", "close"), tap(ready = false))
  }

  @Test fun aBusyRoomOrOneWithoutMicrophoneSaysSoInsteadOfAsking() {
    assertEquals(Decision.BUSY, IntercomAskInbox.decide(req, "family-id", "living-id",
        showingSid = "ffffffffffffffff", onAirSid = null, micBusy = false, micAllowed = true))
    assertEquals(Decision.BUSY, IntercomAskInbox.decide(req, "family-id", "living-id", null, onAirSid = "ffffffffffffffff", micBusy = false, micAllowed = true))
    assertEquals(Decision.BUSY, IntercomAskInbox.decide(req, "family-id", "living-id", null, null, micBusy = true, micAllowed = true))
    assertEquals(Decision.NO_MIC, IntercomAskInbox.decide(req, "family-id", "living-id", null, null, micBusy = false, micAllowed = false))
  }
}
