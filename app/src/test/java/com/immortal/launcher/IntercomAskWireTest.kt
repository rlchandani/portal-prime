package com.immortal.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntercomAskWireTest {
  private val sid = "a1b2c3d4e5f60718"

  @Test fun requestRoundTripsAndIsAddressedToOneRoom() {
    val req = IntercomAskWire.Request(sid, from = "family-id", fromName = "Family Area", to = "living-id")
    val back = IntercomAskWire.decodeRequest(JSONObject(IntercomAskWire.encode(req).toString()))
    assertEquals(req, back)
    assertTrue(back!!.isFor("living-id"))
    assertTrue(!back.isFor("office-id"))
  }

  @Test fun answersAndEndsRoundTrip() {
    for (a in IntercomAskWire.Answer.Kind.entries) {
      val ans = IntercomAskWire.Answer(sid, to = "family-id", kind = a, fromName = "Living Area")
      assertEquals(ans, IntercomAskWire.decodeAnswer(JSONObject(IntercomAskWire.encode(ans).toString())))
    }
    for (w in IntercomAskWire.End.Why.entries) {
      val end = IntercomAskWire.End(sid, to = "living-id", why = w)
      assertEquals(end, IntercomAskWire.decodeEnd(JSONObject(IntercomAskWire.encode(end).toString())))
    }
  }

  @Test fun malformedOrHostileBodiesAreDropped() {
    val good = IntercomAskWire.encode(IntercomAskWire.Request(sid, "family-id", "Family Area", "living-id"))
    assertNull(IntercomAskWire.decodeRequest(JSONObject(good.toString()).put("s", "NOT-HEX")))
    assertNull(IntercomAskWire.decodeRequest(JSONObject(good.toString()).put("to", "bad id with spaces")))
    assertNull(IntercomAskWire.decodeRequest(JSONObject(good.toString()).put("fn", "")))
    assertNull(IntercomAskWire.decodeRequest(JSONObject(good.toString()).apply { remove("rt") }))
    assertNull(IntercomAskWire.decodeAnswer(JSONObject().put("s", sid).put("to", "family-id").put("a", "maybe")))
    assertNull(IntercomAskWire.decodeEnd(JSONObject().put("s", sid).put("to", "x").put("w", "exploded")))
  }

  @Test fun theRequesterNameIsCleanedAndClipped() {
    val long = "Family Area " + "x".repeat(200)
    val req = IntercomAskWire.decodeRequest(IntercomAskWire.encode(
        IntercomAskWire.Request(sid, "family-id", long, "living-id")))
    assertTrue(req!!.fromName.length <= DinnerWire.MAX_NAME)
    assertNull(IntercomAskWire.decodeRequest(JSONObject().put("s", sid).put("rt", "family-id").put("fn", "\n\t").put("to", "living-id")))
  }

  @Test fun everyBodyFitsOneDatagram() {
    val req = IntercomAskWire.encode(IntercomAskWire.Request(sid, "f".repeat(64), "N".repeat(40), "t".repeat(64)))
    assertTrue(req.toString().length < HouseholdMessage.MAX_WIRE_CHARS / 2)
  }
}
