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

  /** What [decide] goes by: the household's settings, the scenes confirmed once, and the car Control Center found. */
  data class Rules(val settings: ControlCenterConfig.Settings, val scenesSeen: Set<String> = emptySet(),
      val car: CcTeslaIds = CcTeslaIds.NONE)

  /** [house] without what kids mode hides on this Portal. */
  fun visible(house: HaDashboardApi.House, s: ControlCenterConfig.Settings): HaDashboardApi.House =
      if (!s.kids) house else house.copy(areas = house.areas.map { a ->
        val shown = a.details.filterNot { CcPolicy.hidden(entity(it), s) }
        a.copy(entityIds = shown.map { it.entityId }, details = shown)
      })

  /** What becomes of [action] now, in [house] as last read. */
  fun decide(action: Action, house: HaDashboardApi.House?, r: Rules): Verdict = when (action) {
    is Action.Tap -> one(action, action.detail, tapCall(action.detail, r.car), house, r)
    is Action.Dim -> one(action, action.detail, CcCall("light", "turn_on", action.detail.entityId), house, r)
    is Action.Temp -> one(action, action.detail, CcCall("climate", "set_temperature", action.detail.entityId,
        guard = if (carRole(action.detail, r.car) != null) CcGuard.VEHICLE else CcGuard.NONE), house, r)
    is Action.AllOff -> allOff(action, r)
    is Action.Scene -> scene(action, house, r)
  }

  private fun one(action: Action, d: HaDashboardApi.Detail, call: CcCall, house: HaDashboardApi.House?, r: Rules): Verdict {
    val e = entity(d)
    val s = r.settings
    if (CcPolicy.hidden(e, s) || CcPolicy.readOnly(e, s) || s.kids && call.guard != CcGuard.NONE) return Verdict.Refuse(KIDS)
    val read = house?.areas?.firstNotNullOfOrNull { a -> a.details.firstOrNull { it.entityId == d.entityId } }
    if (read == null || !takesTap(read, r.car) || !takesTap(d, r.car))
      return Verdict.Refuse("Home Assistant can't reach ${d.friendlyName} right now")
    val ask = CcPolicy.ask(e, call, s)
    return if (ask == CcPolicy.Ask.NONE) Verdict.Send(action) else Verdict.Ask(question(action, e, call, ask, r.car))
  }

  /**
   * Whether the tile acts at all. Without contact none does. In state "unknown" doors, locks and the water don't: nobody
   * could say what the tap would do. Radio blinds and lamps without feedback are always "unknown" and still work.
   */
  fun takesTap(d: HaDashboardApi.Detail, car: CcTeslaIds = CcTeslaIds.NONE): Boolean =
      HaEntityLook.reachable(d) && !(HaEntityLook.unknown(d) && needsState(d, car))

  private fun needsState(d: HaDashboardApi.Detail, car: CcTeslaIds): Boolean =
      d.domain == "lock" || opens(d, car) || d.domain == "switch" && CcPolicy.ask(entity(d),
          CcCall("switch", "turn_off", d.entityId), ControlCenterConfig.Settings()) != CcPolicy.Ask.NONE

  /** A garage, a gate or a part of the car. */
  private fun opens(d: HaDashboardApi.Detail, car: CcTeslaIds): Boolean =
      d.domain == "cover" && (CcKind.of(entity(d)) == CcKind.GARAGE || carRole(d, car) != null)

  private fun question(action: Action, e: CcEntity, call: CcCall, ask: CcPolicy.Ask, car: CcTeslaIds): Question {
    if (call.domain == "switch") { // the only switch that asks is the water main
      val verb = if (call.service == "turn_off") "Turn off" else "Turn on"
      return Question(action, "$verb ${e.name}?", "It controls the water.", verb)
    }
    val (title, text, confirm) = CcPhonePolicy.prompt(e, call, ask, if (car.hasCar) car.label else "the car")
    return Question(action, title, text, confirm)
  }

  /** "All off" takes switches too; one that asks by itself makes the whole button ask. Kids mode leaves out what it hides. */
  private fun allOff(action: Action.AllOff, r: Rules): Verdict {
    val s = r.settings
    val shown = action.copy(details = action.details.filterNot { CcPolicy.hidden(entity(it), s) || s.kids && carRole(it, r.car) != null })
    val asking = shown.details.filter {
      CcPolicy.ask(entity(it), CcCall(it.domain, "turn_off", it.entityId), s) != CcPolicy.Ask.NONE
    }
    if (asking.isEmpty()) return Verdict.Send(shown)
    return Verdict.Ask(Question(shown, "Turn off everything in ${action.roomName}?",
        "That includes ${asking.joinToString { it.friendlyName }}.", "Turn off"))
  }

  /**
   * Scenes by Control Center's rules: one that touches a lock, a door or the alarm asks every time, one that changes
   * many things asks once. One whose members nobody knows could be either, so it asks every time. In kids mode a
   * scene that would ask doesn't run.
   */
  private fun scene(action: Action.Scene, house: HaDashboardApi.House?, r: Rules): Verdict {
    val read = house?.scenes?.firstOrNull { it.id == action.id }
    val members = if (read != null) read.members else action.members
    val now = action.copy(members = members)
    val e = CcEntity(action.id, "", mapOf("friendly_name" to action.name, "entity_id" to members.orEmpty()))
    val call = CcCalls.run(e)
    // Its door may carry a name the rules can't read; the rooms know what it is.
    val door = house?.areas.orEmpty().any { a -> a.details.any { it.entityId in members.orEmpty() && opens(it, r.car) } }
    val ask = CcPolicy.ask(e, call, r.settings, r.scenesSeen)
    if (members != null && !door && ask == CcPolicy.Ask.NONE) return Verdict.Send(now)
    if (r.settings.kids) return Verdict.Refuse(KIDS)
    val plain = question(now, e, call, CcPolicy.Ask.CONFIRM, r.car)
    return Verdict.Ask(when {
      CcPolicy.sensitive(e) -> plain
      members == null -> plain.copy(text = "Home Assistant doesn't say what it changes.")
      door -> plain.copy(text = "It opens or closes a door.")
      else -> plain
    })
  }

  /** The tile as Control Center's rules read it. */
  fun entity(d: HaDashboardApi.Detail): CcEntity = CcEntity(d.entityId, d.state,
      mapOf("friendly_name" to d.friendlyName, "device_class" to (d.deviceClass ?: unnamedDoor(d))))

  /** A cover Home Assistant gave no class but somebody called a garage ("Garagentor" too) or a gate: treat it as one. */
  private fun unnamedDoor(d: HaDashboardApi.Detail): String? {
    if (d.domain != "cover") return null
    val text = "${d.entityId} ${d.friendlyName}".lowercase()
    return if ("garage" in text || "gate" in text.split(NOT_LETTERS)) "garage" else null
  }

  private fun tapCall(d: HaDashboardApi.Detail, car: CcTeslaIds): CcCall {
    val (domain, service) = HaEntityLook.tapService(d)
    val e = entity(d)
    val open = service == "open_cover"
    return when (carRole(d, car)) {
      null -> CcCall(domain, service, d.entityId)
      CcCarRole.LOCK -> if (service == "unlock") CcTeslaCalls.unlock(e) else CcTeslaCalls.lock(e)
      CcCarRole.FRUNK -> CcTeslaCalls.cover(e, open, "Frunk")
      CcCarRole.TRUNK -> CcTeslaCalls.cover(e, open, "Trunk")
      CcCarRole.CHARGE_PORT -> CcTeslaCalls.cover(e, open, "Charge port")
      else -> CcCall(domain, service, d.entityId, guard = CcGuard.VEHICLE)
    }
  }

  /**
   * What [d] is on the car, from the mapping Control Center already has. That one is empty until Control Center has
   * reached Home Assistant and knows one car only, so names are the fallback.
   */
  private fun carRole(d: HaDashboardApi.Detail, car: CcTeslaIds): CcCarRole? =
      car.car.entries.firstOrNull { it.value == d.entityId }?.key ?: when (d.domain) {
        "cover" -> CAR_COVERS.firstOrNull { (word, _) -> word in d.entityId }?.second
        "lock" -> if ("tesla" in d.entityId) CcCarRole.LOCK else null
        else -> null
      }

  /** Whether the platform must be kept from repeating [action] by itself: anything that was asked, and every door. */
  fun once(action: Action, asked: Boolean): Boolean =
      asked || action is Action.Tap && (action.detail.domain == "lock" || action.detail.domain == "cover")

  private const val KIDS = "Not available in kids mode"
  private val NOT_LETTERS = Regex("[^a-z]+")
  private val CAR_COVERS = listOf("frunk" to CcCarRole.FRUNK, "trunk" to CcCarRole.TRUNK, "charge_port" to CcCarRole.CHARGE_PORT)
}

/**
 * Every action of the dashboard passes here, "Try again" included. Nothing is sent and no tile changes while
 * [question] is open. Main thread only; [now] is a clock that never jumps, in ms. [send] gets whether it was asked.
 */
internal class HaDashboardGate(
    private val decide: (Action) -> HaDashboardGuard.Verdict,
    private val now: () -> Long,
    private val send: (Action, Boolean) -> Unit,
    private val refuse: (String) -> Unit,
) {
  var question by mutableStateOf<HaDashboardGuard.Question?>(null)
    private set
  /** When [question] was first on the screen; null until then. */
  private var shownAt: Long? = null

  fun request(action: Action) = when (val v = decide(action)) {
    is HaDashboardGuard.Verdict.Send -> { question = null; send(v.action, false) }
    is HaDashboardGuard.Verdict.Refuse -> { question = null; refuse(v.text) }
    is HaDashboardGuard.Verdict.Ask -> ask(v.question)
  }

  /** The card with [q] was drawn. */
  fun shown(q: HaDashboardGuard.Question) { if (question == q && shownAt == null) shownAt = now() }

  /**
   * Yes to [asked]: sends what is right now, once. If the rules or the devices changed meanwhile so that the question
   * would be another one, that one is asked instead.
   */
  fun confirm(asked: HaDashboardGuard.Question) {
    if (question != asked || tooSoon()) return
    when (val v = decide(asked.action)) {
      is HaDashboardGuard.Verdict.Refuse -> { question = null; refuse(v.text) }
      is HaDashboardGuard.Verdict.Send -> { question = null; send(v.action, true) }
      is HaDashboardGuard.Verdict.Ask ->
        if (v.question == asked) { question = null; send(v.question.action, true) } else ask(v.question)
    }
  }

  /** Cancel, Back or a tap beside the card. */
  fun cancel() { if (!tooSoon()) question = null }

  /** The screen turned, slept or went away: no answer is no. */
  fun dismiss() { question = null }

  /** After a fresh read: a question that no longer applies closes, a changed one is replaced. Never sends. */
  fun recheck() {
    val open = question ?: return
    val v = decide(open.action)
    if (v is HaDashboardGuard.Verdict.Ask) ask(v.question) else question = null
  }

  private fun ask(q: HaDashboardGuard.Question) {
    if (question == q) return
    shownAt = null
    question = q
  }

  /** The second half of a double tap on the tile lands on the card: it must not answer it. */
  private fun tooSoon() = shownAt.let { it == null || now() - it < DOUBLE_TAP_MS }

  companion object { const val DOUBLE_TAP_MS = 400L }
}
