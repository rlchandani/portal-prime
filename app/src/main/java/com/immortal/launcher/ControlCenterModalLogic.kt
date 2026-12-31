/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * What the scene preview and the arming check list (pure, unit tested): the scene's members
 * grouped by kind with the rooms it touches, and the doors, windows, garages and locks that are
 * open right now.
 */
internal data class CcCheckLine(val icon: String, val text: String, val warn: Boolean = false, val entityId: String? = null)

/** What the camera confirm of a garage, gate or door says; [noCamera] stands where the picture would be. */
internal data class CcOpeningWords(val title: String, val body: String, val confirm: String, val cameraLabel: String, val noCamera: String)

internal object CcModalLogic {
  private val KIND_WORDS = listOf(
      CcKind.LIGHT to ("bulb" to ("light" to "lights")),
      CcKind.MEDIA to ("tv" to ("TV or speaker" to "TVs & speakers")),
      CcKind.COVER to ("blinds" to ("blind" to "blinds")),
      CcKind.GARAGE to ("garage" to ("garage door" to "garage doors")),
      CcKind.DOOR to ("door" to ("door" to "doors")),
      CcKind.LOCK to ("lock" to ("lock" to "locks")),
      CcKind.CLIMATE to ("therm" to ("thermostat" to "thermostats")),
      CcKind.FAN to ("fan" to ("fan" to "fans")),
      CcKind.SWITCH to ("power" to ("switch" to "switches")),
  )

  /** "Sets 7 lights", "Sets 2 blinds", … then anything else as "N other devices". */
  fun sceneLines(members: List<String>, entities: Map<String, CcEntity>): List<CcCheckLine> {
    val kinds = members.map { id -> entities[id]?.let { memberKind(it, entities) } }
    val lines = KIND_WORDS.mapNotNull { (kind, words) ->
      val n = kinds.count { it == kind }
      if (n == 0) null else CcCheckLine(words.first, "Sets ${count(n, words.second.first, words.second.second)}")
    }
    val known = KIND_WORDS.map { it.first }.toSet()
    val other = kinds.count { it !in known }
    return if (other == 0) lines else lines + CcCheckLine("sparkle", "Sets ${count(other, "other device", "other devices")}")
  }

  /** A moving house door is a door here, not a blind, and so is a switch that drives one. */
  private fun memberKind(e: CcEntity, entities: Map<String, CcEntity>): CcKind = when (CcPolicy.plainOpening(e, entities)) {
    CcKind.GARAGE -> CcKind.DOOR
    CcKind.LOCK -> CcKind.LOCK
    else -> CcKind.of(e).let { if (it == CcKind.COVER && CcPolicy.opens(e, entities)) CcKind.DOOR else it }
  }

  /** The line under a scene's name: one that touches a lock, a door or the alarm asks every time. Without a member list there is no Undo. */
  fun sceneBody(scene: CcEntity, entities: Map<String, CcEntity>): String =
      if (CcPolicy.sensitive(scene, entities)) "Here's what will happen. It changes locks, doors or the alarm, so it asks every time."
      else if (scene.members.isEmpty()) "Home Assistant doesn't say what it changes. It asks only once."
      else "Here's what will happen. After the first run it's one tap, with Undo."

  /** The question before [call] moves [e]: a garage keeps its own words, a gate or door is asked by name. */
  fun openingWords(e: CcEntity, call: CcCall, camera: Boolean): CcOpeningWords {
    val look = if (camera) "Here's the camera. " else ""
    val noCamera = "No camera beside it in Home Assistant"
    if (CcPolicy.plain(e.id)) return CcPhonePolicy.plain(e, call, CcKind.GARAGE)
        .let { (title, body, confirm) -> CcOpeningWords(title, look + body, confirm, e.name, noCamera) }
    val closing = call.closes
    val verb = if (closing) "Close" else "Open"
    if (e.deviceClass == "garage") return CcOpeningWords("$verb the garage door?",
        if (closing) "Here's the garage camera — make sure the doorway is clear. Stop is always one tap away."
        else "Here's the garage camera. It will stay open until someone closes it.",
        "$verb garage", "Garage", "No garage camera in Home Assistant")
    return CcOpeningWords("$verb ${e.name}?",
        look + if (closing) "Make sure the doorway is clear. Stop is always one tap away." else "It will stay open until someone closes it.",
        verb, e.name, noCamera)
  }

  /** "Living room, Kitchen and 2 more". */
  fun roomsLine(plan: CcPlan?, roomIds: List<String>): String? {
    val names = roomIds.mapNotNull { plan?.room(it)?.name }
    if (names.isEmpty()) return null
    return if (names.size <= MAX_ROOM_NAMES) joinAnd(names)
    else names.take(MAX_ROOM_NAMES).joinToString(", ") + " and ${names.size - MAX_ROOM_NAMES} more"
  }

  /** Open doors, windows and garages, and unlocked locks — kids-hidden ones still count. */
  fun openThings(entities: Map<String, CcEntity>): List<CcEntity> =
      entities.values.filter { e ->
        when (CcKind.of(e)) {
          CcKind.DOOR, CcKind.WINDOW, CcKind.GARAGE -> e.isOpen
          CcKind.LOCK -> e.state == "unlocked" || e.state == "open" || e.state == "jammed"
          else -> false
        }
      }.sortedWith(compareBy({ CcKind.of(it) != CcKind.GARAGE }, { it.name.lowercase() }))

  fun openLine(e: CcEntity): CcCheckLine = when (CcKind.of(e)) {
    CcKind.GARAGE -> CcCheckLine("garage", "${e.name} is open", warn = true, entityId = e.id)
    CcKind.LOCK -> CcCheckLine("unlock", "${e.name} is ${if (e.state == "jammed") "jammed" else "unlocked"}", warn = true, entityId = e.id)
    CcKind.DOOR -> CcCheckLine("door", "${e.name} is open", warn = true, entityId = e.id)
    else -> CcCheckLine("window", "${e.name} is open", warn = true, entityId = e.id)
  }

  /**
   * What is open now, under a scene's question. Only what the scene surely leaves alone gets "a scene won't close it":
   * nobody here knows which state it sets its own members to, so for those, also the ones in its groups, there is no
   * promise either way, and for nothing at all when its members aren't all known.
   */
  fun sceneOpenLines(scene: CcEntity, entities: Map<String, CcEntity>): List<CcCheckLine> {
    val touched = touchedBy(scene, entities)
    return openThings(entities).map { e ->
      val line = openLine(e)
      if (touched == null || e.id in touched) line else line.copy(text = line.text + " — a scene won't close it")
    }
  }

  /** The members of [scene] and of the groups among them; null when a list is missing that could hold a door or lock. */
  private fun touchedBy(scene: CcEntity, entities: Map<String, CcEntity>): Set<String>? {
    if (scene.members.isEmpty()) return null
    val touched = mutableSetOf<String>()
    val left = ArrayDeque(scene.members)
    while (left.isNotEmpty()) {
      val id = left.removeFirst()
      if (!touched.add(id)) continue
      val inside = entities[id]?.members.orEmpty()
      // A cover or lock can be a group too, which only its own entry tells.
      val unknown = if (id.startsWith("group.")) inside.isEmpty() else id !in entities && OPENING_IDS.any { id.startsWith(it) }
      if (unknown) return null
      left.addAll(inside)
    }
    return touched
  }

  /** A garage we can close for the household (a cover, not just a sensor). */
  fun closable(e: CcEntity): Boolean = e.domain == "cover" && CcKind.of(e) == CcKind.GARAGE && e.isOpen && e.state != "closing"

  fun modeName(mode: CcAlarmMode): String = when (mode) {
    CcAlarmMode.DISARM -> "Disarm"; CcAlarmMode.HOME -> "Home"; CcAlarmMode.AWAY -> "Away"
    CcAlarmMode.NIGHT -> "Night"; CcAlarmMode.VACATION -> "Vacation"
  }

  fun openCountLine(n: Int): String = when (n) {
    0 -> "Everything is closed and locked."
    1 -> "1 thing is open:"
    else -> "$n things are open:"
  }

  /** A confirm title. The device's name stays exactly as Home Assistant gives it ("Unlock Stargate Lock?"). */
  fun confirmTitle(e: CcEntity, call: CcCall): String = when (e.domain) {
    "script" -> "Run ${e.name}?"
    "valve" -> if (call.service == "close_valve") "Shut off the water?" else "Turn the water back on?"
    else -> "Unlock ${e.name}?"
  }

  private fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

  private fun joinAnd(names: List<String>): String =
      if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()

  private const val MAX_ROOM_NAMES = 3
  private val OPENING_IDS = listOf("cover.", "lock.")
}
