/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * What a paired phone may do (pure, unit tested). The phone is a household member's own device:
 * kids mode is this Portal's screen setting and doesn't apply, but the household's asks do
 * (unlock, garage, valve, whole-house scenes and ones without a member list; disarm and car unlock/open always ask). An asking
 * call goes only with a confirm ticket the phone earned by showing its confirm (biometric or a
 * dialog) — see [CcRemoteConfirm]. Unknown entities never get a blind call from the phone.
 */
internal object CcPhonePolicy {
  /** The Portal's settings as the phone sees them: same asks, never kids mode. */
  fun settings(portal: ControlCenterConfig.Settings): ControlCenterConfig.Settings =
      portal.copy(portalMode = ControlCenterConfig.MODE_FULL)

  fun ask(e: CcEntity, call: CcCall, portal: ControlCenterConfig.Settings,
          entities: Map<String, CcEntity> = emptyMap(), scenesSeen: () -> Set<String>): CcPolicy.Ask =
      CcPolicy.ask(e, call, settings(portal), seen(e, call, portal, scenesSeen), entities)

  /** While the Portal is in kids mode a yes to unclear covers doesn't count, on the phone neither: it asks again. */
  private fun seen(e: CcEntity, call: CcCall, portal: ControlCenterConfig.Settings, scenesSeen: () -> Set<String>): Set<String> =
      if (!CcPolicy.remembers(e, call)) emptySet() else if (portal.kids) scenesSeen().filterNot(CcUnclear::isYes).toSet() else scenesSeen()

  /** What a ticket is good for: the call [key], and what its question was about. If that changed, the phone is asked again. */
  fun ticketFor(key: String, e: CcEntity, entities: Map<String, CcEntity>): String = "$key|${CcUnclear.asked(e, entities)}"

  /** Null when [call] may go now; else the refusal. [confirmed] = a valid ticket for exactly this call. */
  fun refusal(e: CcEntity, call: CcCall, portal: ControlCenterConfig.Settings, confirmed: Boolean,
              entities: Map<String, CcEntity> = emptyMap(), scenesSeen: () -> Set<String>): String? =
      CcPolicy.refusal(e, call, settings(portal), confirmed, entities) { seen(e, call, portal, scenesSeen) }

  /** The question before a switch or button that drives a door, a lock or the water ([CcPolicy.plainOpening]). It can't say which way. */
  fun plain(e: CcEntity, call: CcCall, drives: CcKind): Triple<String, String, String> {
    val verb = when (call.service) { "turn_on" -> "Turn on"; "turn_off" -> "Turn off"; "press" -> "Press"; else -> "Switch" }
    return Triple("$verb ${e.name}?", when (drives) {
      CcKind.VALVE -> "It controls the water."
      CcKind.LOCK -> "It locks or unlocks a door. Anyone at the door can come in once it's unlocked."
      else -> "It opens or closes a door. Check the doorway is clear."
    }, verb)
  }

  /**
   * The phone's confirm sheet: title, body and button for an asking call (household words, as on the Portal). [once]: a
   * yes to a scene without a member list, or to unclear covers, is kept; while the Portal is in kids mode it isn't.
   */
  fun prompt(e: CcEntity, call: CcCall, ask: CcPolicy.Ask, carName: String,
             entities: Map<String, CcEntity> = emptyMap(), once: Boolean = true): Triple<String, String, String> = when {
    call.guard == CcGuard.CONFIRM -> CcTeslaCalls.confirm(carName, call)
    CcPolicy.plainOpening(e, entities) != null -> plain(e, call, CcPolicy.plainOpening(e, entities) ?: CcKind.GARAGE)
    ask == CcPolicy.Ask.PIN -> Triple("${CcAlarmMode.entries.firstOrNull { it.service == call.service }?.label ?: "Change the alarm"}?",
        if (e.codeFormat != null) "Enter the alarm code." else "Confirm it's you.", "Confirm")
    call.domain == "lock" -> Triple("Unlock ${e.name}?", "Anyone at the door can come in once it's unlocked.", "Unlock")
    call.domain == "cover" -> (if (call.closes) "Close" else "Open").let {
      Triple("$it ${e.name}?", CcUnclear.question(e, entities, once) ?: "Check the doorway is clear.", it)
    }
    call.domain == "valve" && call.service == "close_valve" -> Triple("Shut off ${e.name}?", "Stops all taps until it's turned back on.", "Shut off")
    call.domain == "valve" -> Triple("Turn ${e.name} back on?", "Water flows again.", "Turn on")
    call.domain == "scene" || call.domain == "script" -> Triple("Run ${e.name}?",
        CcUnclear.question(e, entities, once) ?: when {
          CcPolicy.sensitive(e, entities) -> "It changes locks, doors or the alarm."
          e.members.isEmpty() -> "Home Assistant doesn't say what it changes." + if (once) " It asks only once." else ""
          else -> "It changes ${e.members.size} things around the house."
        }, "Run")
    else -> Triple("${call.label.ifBlank { e.name }}?", "Confirm it's you.", "Confirm")
  }
}

/** The phone's live-state lease on this Portal's Home Assistant subscription. */
internal object CcRemoteWatch {
  /** Each phone read renews it; the phone polls far more often while its screen is open. */
  const val LEASE_MS = 45_000L
  const val EXPIRY_SLACK_MS = 500L
}
