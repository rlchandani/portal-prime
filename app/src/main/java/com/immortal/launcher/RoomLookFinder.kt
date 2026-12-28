/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONArray
import org.json.JSONObject

/** A button or a person from Home Assistant, to choose in Settings. */
internal data class RoomLookChoice(val id: String, val name: String)

internal sealed interface RoomLookFound {
  /**
   * What can be paired. [target] has a new webhook id, for this one pairing. [tokenUserLeftOut]: the person the Portals'
   * token belongs to is in Home Assistant but not in [people]. [toString] is redacted.
   */
  class Choices(val target: RoomLookTarget, val haMark: String, val buttons: List<RoomLookChoice>, val people: List<RoomLookChoice>,
                val tokenUserLeftOut: Boolean) : RoomLookFound {
    override fun toString(): String = "Choices(hidden)"
  }
  data class Problem(val why: RoomLookProblem) : RoomLookFound
}

/**
 * Looks up what Settings needs for a pairing, over [ha], so reaching this point also proves that HTTPS works and that
 * this Portal trusts the certificate. Blocks.
 *
 * The owner of the token can't be the person who may ask. Every Portal here acts in Home Assistant as that user, so a
 * script run from the phone remote, a routine or another Portal would look exactly like that person's own press.
 */
internal class RoomLookFinder(private val ha: RoomLookHa = RoomLookHa()) {
  fun find(url: String, token: String): RoomLookFound {
    val mark = RoomLookPairing.mark(url, token) ?: return RoomLookFound.Problem(RoomLookProblem.NOT_CONNECTED)
    val target = RoomLookTarget.of(url, RoomLookTarget.newWebhookId()) ?: return RoomLookFound.Problem(addressProblem(url))
    val tokenUser = when (val a = ha.tokenUser(target, token)) {
      is RoomLookAnswer.Failed -> return RoomLookFound.Problem(a.why)
      is RoomLookAnswer.Text -> a.text
    }
    if (!RoomLookPairing.isUser(tokenUser)) return RoomLookFound.Problem(RoomLookProblem.BAD_ANSWER)
    return when (val a = ha.get(target, token, "api/states")) {
      is RoomLookAnswer.Failed -> RoomLookFound.Problem(a.why)
      is RoomLookAnswer.Text -> choices(a.text, target, mark, tokenUser) ?: RoomLookFound.Problem(RoomLookProblem.BAD_ANSWER)
    }
  }

  companion object {
    internal fun addressProblem(url: String): RoomLookProblem =
        if (url.trim().startsWith("http://", ignoreCase = true)) RoomLookProblem.NO_HTTPS else RoomLookProblem.BAD_ADDRESS

    /** From `/api/states`. A `person` carries the id of its Home Assistant user, when it has one. Pure. */
    internal fun choices(states: String, target: RoomLookTarget, mark: String, tokenUser: String): RoomLookFound.Choices? {
      val all = runCatching { JSONArray(states) }.getOrNull() ?: return null
      val entities = (0 until all.length()).mapNotNull { all.optJSONObject(it) }
      val buttons = entities.map { choice(it, it.optString("entity_id")) }.filter { RoomLookPairing.isButton(it.id) }
      val people = entities.filter { it.optString("entity_id").startsWith("person.") }
          .map { choice(it, it.optJSONObject("attributes")?.optString("user_id").orEmpty()) }
          .filter { RoomLookPairing.isUser(it.id) }.distinctBy { it.id }
      // Helpers made for this come before the buttons of devices, which do something else as well.
      val order = compareBy<RoomLookChoice> { !isHelper(it) }.thenBy { it.name.lowercase() }
      return RoomLookFound.Choices(target, mark, buttons.sortedWith(order),
          people.filter { it.id != tokenUser }.sortedBy { it.name.lowercase() }, people.any { it.id == tokenUser })
    }

    fun isHelper(button: RoomLookChoice): Boolean = button.id.startsWith("input_button.")

    private fun choice(entity: JSONObject, id: String): RoomLookChoice =
        RoomLookChoice(id, entity.optJSONObject("attributes")?.optString("friendly_name").orEmpty()
            .ifBlank { entity.optString("entity_id") })
  }
}
