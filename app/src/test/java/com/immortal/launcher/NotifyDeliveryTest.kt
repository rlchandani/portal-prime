/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyDeliveryTest {
  private class FakePort : NotifyDelivery.Port {
    val log = ArrayList<String>()
    var ready = true
    var dnd = false
    var allowed = true
    var tap: (() -> Unit)? = null
    override fun overlayReady() = ready
    var critical = false
    override fun criticalUp() = critical
    override fun wakeScreen() { log += "wake" }
    override fun show(spec: NotifyPayload, onTap: (() -> Unit)?) { log += "show"; tap = onTap }
    override fun openTarget(target: String) { log += "open $target" }
    override fun doNotDisturb() = dnd
    var quiet = false
    override fun quietHours() = quiet
    override fun imageAllowed(source: String) = allowed
    override fun playSound(source: String, volume: Float): Boolean { log += "sound"; return allowed }
    override fun stopAudio() { log += "stopAudio" }
    override fun stopSpeech() { log += "stopSpeech" }
  }

  private val port = FakePort()
  private val spoken = ArrayList<String>()
  private var answer: SpeakResult? = SpeakResult.QUEUED

  private fun deliver(json: String, http: Boolean = true) = NotifyDelivery(port).deliver(NotifyPayload.parse(json)!!, http) { text, volume, delay ->
    spoken += "$text@$volume+$delay"
    answer
  }

  @Test fun aPlainMessageBehavesAsBefore() {
    val r = deliver("""{"message":"Door"}""")
    assertEquals(listOf("wake", "show"), port.log)
    assertNull("a tap only dismisses", port.tap)
    assertTrue(spoken.isEmpty())
    assertEquals("""{"image":"not_requested","ok":true,"shown":true,"sound":"not_requested","speak":"not_requested"}""", sorted(r.json()))
  }

  @Test fun aMessageDuringACriticalAlertWaitsAndSaysSo() {
    port.critical = true
    val r = deliver("""{"message":"Washer is done","image":"http://192.0.2.1/a.jpg"}""")
    assertTrue("kept for later, not dropped", "show" in port.log)
    assertFalse(r.shown)
    assertTrue(r.delivered)
    val json = r.json()
    assertTrue(json.getBoolean("ok") && json.getBoolean("waiting"))
    assertEquals("critical_alert_on_screen", json.getString("shownProblem"))
    assertEquals("accepted", json.getString("image"))
  }

  @Test fun theScreenStaysAsItIsWhenAsked() {
    deliver("""{"message":"Door","wake_screen":false}""")
    assertEquals(listOf("show"), port.log)
  }

  @Test fun speakOffStillShowsTheMessageAndSaysSo() {
    answer = SpeakResult.OFF
    val json = deliver("""{"message":"Door","speak":"Someone is at the door"}""").json()
    assertTrue(json.getBoolean("ok") && json.getBoolean("shown"))
    assertEquals("off", json.getString("speak"))
    assertTrue("Settings" in json.getString("speakMessage"))
  }

  @Test fun nothingDeliveredIsNotOk() {
    answer = SpeakResult.NO_ENGINE
    val r = deliver("""{"speak":"Dinner"}""")
    assertFalse(r.delivered)
    assertEquals("nothing_delivered", r.json().getString("error"))
    assertTrue("no screen work for words alone", port.log.isEmpty())
    port.ready = false
    assertEquals("screen_service_not_ready", deliver("""{"message":"x"}""").json().getString("shownProblem"))
  }

  @Test fun aChimeComesBeforeTheWords() {
    deliver("""{"speak":"Dinner","sound":"http://nas.local/a.mp3","volume":0.5}""")
    deliver("""{"speak":"Dinner"}""")
    assertEquals(listOf("Dinner@0.5+1300", "Dinner@1.0+0"), spoken)
  }

  @Test fun doNotDisturbAndRefusedSourcesAreReported() {
    port.dnd = true
    assertEquals("do_not_disturb", deliver("""{"message":"x","sound":"/a"}""").sound)
    assertFalse("sound" in port.log)
    port.dnd = false
    port.allowed = false
    assertEquals("refused_source", deliver("""{"sound":"/a"}""").sound)
  }

  /** Anything with the token can send a sound over HTTP; a doorbell over MQTT must still ring at night. */
  @Test fun quietHoursSilenceASoundOverHttpOnly() {
    port.quiet = true
    assertEquals("quiet_hours", deliver("""{"message":"x","sound":"/a"}""").sound)
    assertFalse("sound" in port.log)
    assertEquals("accepted", deliver("""{"message":"x","sound":"/a"}""", http = false).sound)
  }

  @Test fun thePictureIsReported() {
    assertEquals("accepted", deliver("""{"message":"x","image":"http://nas.local/a.jpg"}""").image)
    assertEquals("not_shown", deliver("""{"speak":"x","image":"http://nas.local/a.jpg"}""").image)
    port.allowed = false
    assertEquals("refused_source", deliver("""{"message":"x","image":"http://8.8.8.8/a.jpg"}""").json().getString("image"))
  }

  @Test fun stopComesFirstAndCanStandAlone() {
    assertTrue(deliver("""{"stop":true}""").json().getBoolean("stopped"))
    deliver("""{"stop":true,"message":"x"}""")
    assertEquals(listOf("stopAudio", "stopAudio", "wake", "show"), port.log)
  }

  @Test fun tappingASpokenMessageSilencesIt() {
    deliver("""{"message":"x","speak":"y","on_tap":"lovelace"}""")
    port.log.clear()
    port.tap!!()
    assertEquals(listOf("stopSpeech", "open lovelace"), port.log)
  }

  @Test fun onlyRealTextIsReadOut() {
    listOf("""{"speak":null}""", """{"speak":5}""", """{"speak":"  "}""", """{"stop":false}""").forEach {
      assertNull(it, NotifyPayload.parse(it))
    }
    assertNull(NotifyPayload.parse("""{"message":"x","speak":null}""")!!.speak)
  }

  private fun api(notify: FakeFleetNotify = FakeFleetNotify()) = FleetNotifyApi(notify)
  private fun post(api: FleetNotifyApi, body: String) = api.handle(FleetReq.of("POST", "/notify", body))

  @Test fun httpAnswersWithWhatHappened() {
    val fake = FakeFleetNotify()
    assertEquals(200, post(api(fake), """{"message":"x"}""").status)
    assertEquals("x", fake.last!!.message)
    fake.result = NotifyResult(speak = SpeakResult.QUIET_HOURS)
    val refused = post(api(fake), """{"speak":"x"}""")
    assertEquals(409, refused.status)
    assertEquals("quiet_hours", FleetReq.json(refused).getString("speak"))
  }

  @Test fun httpTellsGarbageFromNothingToDo() {
    val fake = FakeFleetNotify()
    assertEquals("400 bad_json", FleetReq.outcome(post(api(fake), "nope")))
    assertEquals("400 empty_payload", FleetReq.outcome(post(api(fake), "{}")))
    assertEquals("400 empty_payload", FleetReq.outcome(post(api(fake), "")))
    assertNull(fake.last)
    assertEquals(200, api(fake).handle(FleetReq.of("GET", "/notify")).status)
    assertEquals(405, api(fake).handle(FleetReq.of("DELETE", "/notify")).status)
  }

  private fun sorted(json: JSONObject) = json.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { k ->
    "\"$k\":" + json.get(k).let { if (it is String) "\"$it\"" else "$it" }
  }
}

internal class FakeFleetNotify : FleetNotify {
  var last: NotifyPayload? = null
  var result = NotifyResult(shown = true)
  override fun notify(spec: NotifyPayload): NotifyResult { last = spec; return result }
  override fun notifyStatus(): JSONObject = JSONObject().put("ok", true)
}
