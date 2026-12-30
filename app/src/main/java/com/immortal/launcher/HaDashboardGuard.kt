/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.immortal.launcher.HaDashboardSession.Action

/**
 * Which of the dashboard's actions may go, which ask first and which are refused. The rules are Control
 * Center's own ([CcPolicy], with the household's settings); this only puts a tile into the form they read.
 * Pure, unit-tested ([HaDashboardGuardTest]).
 */
internal object HaDashboardGuard {
  /** The plain question before [action]; it names what happens and [confirm] is the button that does it. */
  data class Question(val action: Action, val title: String, val text: String, val confirm: String)

  sealed interface Verdict {
    data class Send(val action: Action) : Verdict
    data class Ask(val question: Question) : Verdict
    data class Refuse(val text: String) : Verdict
  }

  /** [house] without what kids mode hides on this Portal. */
  fun visible(house: HaDashboardApi.House, s: ControlCenterConfig.Settings): HaDashboardApi.House =
      if (!s.kids) house else house.copy(areas = house.areas.map { a ->
        val shown = a.details.filterNot { CcPolicy.hidden(entity(it), s) }
        a.copy(entityIds = shown.map { it.entityId }, details = shown)
      })

  /** What becomes of [action] now, in [house] as last read. */
  fun decide(action: Action, house: HaDashboardApi.House?, s: ControlCenterConfig.Settings): Verdict = when (action) {
    is Action.Tap -> one(action, action.detail, tapCall(action.detail), house, s)
    is Action.Dim -> one(action, action.detail, CcCall("light", "turn_on", action.detail.entityId), house, s)
    is Action.Temp -> one(action, action.detail, CcCall("climate", "set_temperature", action.detail.entityId), house, s)
    is Action.AllOff -> allOff(action, s)
    is Action.Scene -> scene(action, s)
  }

  private fun one(action: Action, d: HaDashboardApi.Detail, call: CcCall, house: HaDashboardApi.House?,
      s: ControlCenterConfig.Settings): Verdict {
    val e = entity(d)
    if (CcPolicy.hidden(e, s) || CcPolicy.readOnly(e, s) || s.kids && call.guard != CcGuard.NONE) return Verdict.Refuse(KIDS)
    val read = house?.areas?.firstNotNullOfOrNull { a -> a.details.firstOrNull { it.entityId == d.entityId } }
    if (read == null || !HaEntityLook.reachable(read) || !HaEntityLook.reachable(d))
      return Verdict.Refuse("Home Assistant can't reach ${d.friendlyName} right now")
    val ask = CcPolicy.ask(e, call, s)
    return if (ask == CcPolicy.Ask.NONE) Verdict.Send(action) else Verdict.Ask(question(action, e, call, ask))
  }

  private fun question(action: Action, e: CcEntity, call: CcCall, ask: CcPolicy.Ask): Question {
    if (call.domain == "switch") { // the only switch that asks is the water main
      val verb = if (call.service == "turn_off") "Turn off" else "Turn on"
      return Question(action, "$verb ${e.name}?", "It controls the water.", verb)
    }
    val (title, text, confirm) = CcPhonePolicy.prompt(e, call, ask, CAR)
    return Question(action, title, text, confirm)
  }

  /** "All off" takes switches too; one that asks by itself makes the whole button ask. */
  private fun allOff(action: Action.AllOff, s: ControlCenterConfig.Settings): Verdict {
    val shown = action.copy(details = action.details.filterNot { CcPolicy.hidden(entity(it), s) })
    val asking = shown.details.filter {
      CcPolicy.ask(entity(it), CcCall(it.domain, "turn_off", it.entityId), s) != CcPolicy.Ask.NONE
    }
    if (asking.isEmpty()) return Verdict.Send(shown)
    return Verdict.Ask(Question(shown, "Turn off everything in ${action.roomName}?",
        "That includes ${asking.joinToString { it.friendlyName }}.", "Turn off"))
  }

  /** A scene named after a lock, a door or the alarm asks, as in Control Center. Its members aren't known here. */
  private fun scene(action: Action.Scene, s: ControlCenterConfig.Settings): Verdict {
    val e = CcEntity(action.id, "", mapOf("friendly_name" to action.name))
    val call = CcCalls.run(e)
    val ask = CcPolicy.ask(e, call, s)
    return if (ask == CcPolicy.Ask.NONE) Verdict.Send(action) else Verdict.Ask(question(action, e, call, ask))
  }

  /** The tile as Control Center's rules read it. */
  fun entity(d: HaDashboardApi.Detail): CcEntity = CcEntity(d.entityId, d.state,
      mapOf("friendly_name" to d.friendlyName, "device_class" to (d.deviceClass ?: unnamedDoor(d))))

  /** A cover Home Assistant gave no class but somebody called a garage or gate: treat it as one, so it asks. */
  private fun unnamedDoor(d: HaDashboardApi.Detail): String? =
      if (d.domain == "cover" && "${d.entityId} ${d.friendlyName}".lowercase().split(NOT_LETTERS).any { it in DOOR_WORDS }) "garage"
      else null

  private fun tapCall(d: HaDashboardApi.Detail): CcCall {
    val service = HaEntityLook.tapService(d)
    val part = if (service.service == "open_cover") CAR_PARTS.entries.firstOrNull { it.key in d.entityId }?.value else null
    return CcCall(service.domain, service.service, d.entityId, label = part.orEmpty(),
        guard = if (part != null) CcGuard.CONFIRM else CcGuard.NONE)
  }

  private const val KIDS = "Not available in kids mode"
  private const val CAR = "the car"
  private val NOT_LETTERS = Regex("[^a-z]+")
  private val DOOR_WORDS = setOf("garage", "gate")
  /** Opening these always asks in Control Center; the label picks the question ([CcTeslaCalls.confirm]). */
  private val CAR_PARTS = linkedMapOf("frunk" to "Frunk", "trunk" to "Trunk", "charge_port" to "Charge port")
}

/**
 * Every action of the dashboard passes here, "Try again" included. Nothing is sent and no tile changes while
 * [question] is open. Main thread only; [now] is a clock that never jumps, in ms.
 */
internal class HaDashboardGate(
    private val settings: () -> ControlCenterConfig.Settings,
    private val house: () -> HaDashboardApi.House?,
    private val now: () -> Long,
    private val send: (Action) -> Unit,
    private val refuse: (String) -> Unit,
) {
  var question by mutableStateOf<HaDashboardGuard.Question?>(null)
    private set
  private var askedAt = 0L

  fun request(action: Action) {
    question = null
    when (val v = HaDashboardGuard.decide(action, house(), settings())) {
      is HaDashboardGuard.Verdict.Send -> send(v.action)
      is HaDashboardGuard.Verdict.Refuse -> refuse(v.text)
      is HaDashboardGuard.Verdict.Ask -> { askedAt = now(); question = v.question }
    }
  }

  /** Yes to [asked]: sends it once, if it is still the open question and still possible. */
  fun confirm(asked: HaDashboardGuard.Question) {
    if (question != asked || tooSoon()) return
    question = null
    val v = HaDashboardGuard.decide(asked.action, house(), settings())
    if (v is HaDashboardGuard.Verdict.Refuse) refuse(v.text) else send(asked.action)
  }

  /** Cancel, Back or a tap beside the card. */
  fun cancel() { if (!tooSoon()) question = null }

  /** The screen turned, slept or went away: no answer is no. */
  fun dismiss() { question = null }

  /** After a fresh read: a question about something now hidden, gone or unreachable closes. */
  fun recheck() {
    val open = question ?: return
    if (HaDashboardGuard.decide(open.action, house(), settings()) is HaDashboardGuard.Verdict.Refuse) question = null
  }

  /** The second half of a double tap on the tile lands on the card: it must not answer it. */
  private fun tooSoon() = now() - askedAt < DOUBLE_TAP_MS

  companion object { const val DOUBLE_TAP_MS = 400L }
}
