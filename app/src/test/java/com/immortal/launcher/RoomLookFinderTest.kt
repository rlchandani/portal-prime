/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Settings finds in Home Assistant before a pairing, and when it says no. */
class RoomLookFinderTest {
  private val ha = RoomLookFakeHa()
  private val owner = "f".repeat(32)
  private val guest = "e".repeat(32)
  private val finder = RoomLookFinder(RoomLookHa(RoomLookCertificate.local.trusting, 5_000L))

  @After fun stop() = ha.close()

  private fun entity(id: String, name: String?, user: Any? = null) = JSONObject().put("entity_id", id).put("state", "unknown")
      .put("attributes", JSONObject().putOpt("friendly_name", name).putOpt("user_id", user))

  private fun home() = JSONArray(listOf(
      entity("button.printer_restart", "A printer"), entity("input_button.portal_picture", "Portal picture"),
      entity("light.lamp", "Lamp"), entity("input_button.nameless", null),
      entity("person.owner", "Owner", owner), entity("person.other", "Other", RoomLookFixtures.USER), entity("person.guest", "Guest", guest),
      entity("person.no_login", "No login", JSONObject.NULL), entity("person.child", "Child")))

  private fun problem(url: String = ha.base, token: String = RoomLookFakeHa.TOKEN, by: RoomLookFinder = finder): RoomLookProblem? =
      (by.find(url, token) as? RoomLookFound.Problem)?.why

  @Test fun buttonsAndPeopleAreFoundHelpersFirst() {
    ha.states = home()
    val found = finder.find(ha.base, RoomLookFakeHa.TOKEN) as RoomLookFound.Choices
    assertEquals(listOf("input_button.nameless", "input_button.portal_picture", "button.printer_restart"), found.buttons.map { it.id })
    assertEquals("input_button.nameless", found.buttons.first().name)
    assertEquals(RoomLookPairing.mark(ha.base, RoomLookFakeHa.TOKEN), found.haMark)
    assertEquals(ha.base, found.target.base)
    val again = finder.find(ha.base, RoomLookFakeHa.TOKEN) as RoomLookFound.Choices
    assertNotEquals("a new secret for every pairing", found.target.webhookId, again.target.webhookId)
    assertFalse(ha.base in "$found" || found.target.webhookId in "$found")
  }

  /** Every Portal acts as the token's owner, so that user's presses don't prove a person. */
  @Test fun theOwnerOfTheTokenCannotBeChosen() {
    ha.states = home()
    val found = finder.find(ha.base, RoomLookFakeHa.TOKEN) as RoomLookFound.Choices
    assertEquals(listOf(guest, RoomLookFixtures.USER), found.people.map { it.id })
    assertTrue(found.tokenUserLeftOut)
  }

  @Test fun plainHttpIsRefusedBeforeAnythingIsSent() {
    assertEquals(RoomLookProblem.NO_HTTPS, problem(url = ha.base.replace("https:", "http:")))
    assertEquals(RoomLookProblem.NO_HTTPS, problem(url = "HTTP://ha.example"))
    assertTrue(ha.seen.isEmpty())
  }

  @Test fun anUntrustedCertificateGetsNoToken() {
    assertEquals(RoomLookProblem.CERTIFICATE, problem(by = RoomLookFinder(RoomLookHa(timeoutMs = 5_000L))))
    assertTrue("${ha.seen}", ha.seen.isEmpty())
  }

  @Test fun everyOtherFailureHasItsOwnReason() {
    assertEquals(RoomLookProblem.NOT_CONNECTED, problem(url = ""))
    assertEquals(RoomLookProblem.NOT_CONNECTED, problem(token = ""))
    assertEquals(RoomLookProblem.BAD_ADDRESS, problem(url = "ha.example"))
    assertEquals(RoomLookProblem.TOKEN_REFUSED, problem(token = "another"))
    ha.tokenUser = ""
    assertEquals(RoomLookProblem.BAD_ANSWER, problem())
    ha.close()
    assertEquals(RoomLookProblem.UNREACHABLE, problem())
  }

  @Test fun aHomeAssistantThatHangsDoesNotHangSettings() {
    val quick = RoomLookFinder(RoomLookHa(RoomLookCertificate.local.trusting, 1_000L))
    listOf("upgrade", "auth", "state").forEach {
      ha.silent = setOf(it)
      assertEquals(it, RoomLookProblem.UNREACHABLE, problem(by = quick))
    }
  }

  @Test fun anAnswerThatIsNoListIsNotAnEmptyHome() {
    fun choices(text: String) = RoomLookFinder.choices(text, RoomLookFixtures.target, RoomLookFixtures.mark, owner)
    assertEquals(null, choices("{}"))
    assertEquals(0, choices("[]")?.buttons?.size)
  }

  @Test fun aTokenWithImpossibleCharactersIsRefusedNotThrown() = assertEquals(RoomLookAnswer.Failed(RoomLookProblem.TOKEN_REFUSED),
      RoomLookHa().get(RoomLookFixtures.target, "line\nbreak", "api/states"))
}
