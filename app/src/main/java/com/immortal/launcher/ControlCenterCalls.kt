/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Home Assistant service call plus the state the UI shows until HA echoes it ([optimistic]).
 * Built only by [CcCalls]; sent by the runtime over the websocket (`call_service`). [data] values
 * are JSON-safe (numbers, strings, booleans, lists of numbers).
 */
@Immutable
internal data class CcCall(
    val domain: String,
    val service: String,
    val entityId: String?,
    val data: Map<String, Any> = emptyMap(),
    val optimistic: CcOptimistic? = null,
    /** Short past-tense label for the Undo toast, e.g. "Floor lamp off". */
    val label: String = "",
    /** A car command ([CcTeslaCalls]): kids mode never sends it, and [CcGuard.CONFIRM] always asks first. */
    val guard: CcGuard = CcGuard.NONE,
) {
  /** Moves a cover shut, by its button or its slider. */
  val closes: Boolean get() = service == "close_cover" || service == "set_cover_position" && data["position"] == 0

  fun toMessage(id: Int): JSONObject = JSONObject().put("id", id).put("type", "call_service")
      .put("domain", domain).put("service", service)
      .put("service_data", JSONObject().apply { data.forEach { (k, v) -> put(k, if (v is List<*>) JSONArray(v) else v) } })
      .apply { entityId?.let { put("target", JSONObject().put("entity_id", it)) } }
}

/** How [CcPolicy] treats a car command, whatever entity it targets. */
internal enum class CcGuard { NONE, VEHICLE, CONFIRM }

/** Fields the UI overrides while a call is in flight; null = leave as HA says. */
@Immutable
internal data class CcOptimistic(
    val state: String? = null,
    val brightnessPct: Int? = null,
    val rgb: Int? = null,
    val kelvin: Int? = null,
    val position: Int? = null,
    val targetTemp: Double? = null,
    val hvacMode: String? = null,
    val percentage: Int? = null,
    val volume: Float? = null,
) {
  /** [e] as the user should see it right now. */
  fun applyTo(e: CcEntity): CcEntity {
    var a = e.attrs
    brightnessPct?.let { a = a + ("brightness" to Math.round(it * BYTE / PCT)) }
    rgb?.let { a = a + ("rgb_color" to listOf((it shr 16) and BYTE, (it shr 8) and BYTE, it and BYTE)) + ("color_mode" to "rgb") }
    kelvin?.let { a = a + ("color_temp_kelvin" to it) + ("color_mode" to "color_temp") }
    position?.let { a = a + ("current_position" to it) }
    targetTemp?.let { a = a + ("temperature" to it) }
    percentage?.let { a = a + ("percentage" to it) }
    volume?.let { a = a + ("volume_level" to it.toDouble()) }
    return e.copy(state = hvacMode ?: state ?: e.state, attrs = a)
  }

  /** HA's echo matches what we asked for (so the override can go). */
  fun matches(e: CcEntity): Boolean =
      (state == null || e.state == state) &&
          (hvacMode == null || e.state == hvacMode) &&
          (brightnessPct == null || e.brightnessPct?.let { kotlin.math.abs(it - brightnessPct) <= 2 } == true) &&
          (position == null || e.position?.let { kotlin.math.abs(it - position) <= 2 } == true) &&
          (targetTemp == null || e.targetTemp == targetTemp) &&
          (percentage == null || e.percentage == percentage) &&
          (rgb == null || e.rgb != null) && (kelvin == null || e.colorTempK != null) &&
          (volume == null || e.volume?.let { kotlin.math.abs(it - volume) < 0.02f } == true)

  private companion object {
    const val BYTE = 255
    const val PCT = 100f
  }
}

/** Builders for every control the Control Center offers (pure, unit tested). */
internal object CcCalls {
  fun lightPower(e: CcEntity, on: Boolean) = CcCall("light", if (on) "turn_on" else "turn_off", e.id,
      optimistic = CcOptimistic(state = if (on) "on" else "off"), label = "${e.name} ${if (on) "on" else "off"}")

  fun brightness(e: CcEntity, pct: Int): CcCall {
    val p = pct.coerceIn(0, 100)
    return if (p == 0) lightPower(e, false)
    else CcCall("light", "turn_on", e.id, mapOf("brightness_pct" to p), CcOptimistic(state = "on", brightnessPct = p), "${e.name} $p%")
  }

  fun color(e: CcEntity, rgb: Int) = CcCall("light", "turn_on", e.id,
      mapOf("rgb_color" to listOf((rgb shr 16) and 0xff, (rgb shr 8) and 0xff, rgb and 0xff)),
      CcOptimistic(state = "on", rgb = rgb), "${e.name} colour")

  fun kelvin(e: CcEntity, k: Int): CcCall {
    val clamped = k.coerceIn(e.minKelvin, e.maxKelvin)
    return CcCall("light", "turn_on", e.id, mapOf("color_temp_kelvin" to clamped), CcOptimistic(state = "on", kelvin = clamped), "${e.name} white")
  }

  /** On/off for switches, fans, input_booleans and appliances. */
  fun power(e: CcEntity, on: Boolean): CcCall {
    val domain = if (e.domain == "light") return lightPower(e, on) else e.domain
    return CcCall(domain, if (on) "turn_on" else "turn_off", e.id, optimistic = CcOptimistic(state = if (on) "on" else "off"),
        label = "${e.name} ${if (on) "on" else "off"}")
  }

  fun fanSpeed(e: CcEntity, pct: Int): CcCall {
    val p = pct.coerceIn(0, 100)
    return if (p == 0) power(e, false)
    else CcCall("fan", "set_percentage", e.id, mapOf("percentage" to p), CcOptimistic(state = "on", percentage = p), "${e.name} $p%")
  }

  fun lock(e: CcEntity) = CcCall("lock", "lock", e.id, optimistic = CcOptimistic(state = "locking"), label = "${e.name} locked")
  fun unlock(e: CcEntity) = CcCall("lock", "unlock", e.id, optimistic = CcOptimistic(state = "unlocking"), label = "${e.name} unlocked")

  fun coverOpen(e: CcEntity) = CcCall("cover", "open_cover", e.id, optimistic = CcOptimistic(state = "opening"), label = "${e.name} opening")
  fun coverClose(e: CcEntity) = CcCall("cover", "close_cover", e.id, optimistic = CcOptimistic(state = "closing"), label = "${e.name} closing")
  fun coverStop(e: CcEntity) = CcCall("cover", "stop_cover", e.id, label = "${e.name} stopped")
  fun coverPosition(e: CcEntity, pct: Int): CcCall {
    val p = pct.coerceIn(0, 100)
    return CcCall("cover", "set_cover_position", e.id, mapOf("position" to p), CcOptimistic(position = p), "${e.name} $p% open")
  }

  fun valveClose(e: CcEntity) = CcCall("valve", "close_valve", e.id, optimistic = CcOptimistic(state = "closing"), label = "${e.name} closed")
  fun valveOpen(e: CcEntity) = CcCall("valve", "open_valve", e.id, optimistic = CcOptimistic(state = "opening"), label = "${e.name} opened")

  fun temperature(e: CcEntity, t: Double): CcCall {
    val step = e.tempStep.takeIf { it > 0 } ?: 1.0
    val snapped = (Math.round(t / step) * step).coerceIn(e.minTemp, e.maxTemp)
    return CcCall("climate", "set_temperature", e.id, mapOf("temperature" to snapped), CcOptimistic(targetTemp = snapped),
        "${e.name} ${format(snapped)}°")
  }

  fun hvacMode(e: CcEntity, mode: String) = CcCall("climate", "set_hvac_mode", e.id, mapOf("hvac_mode" to mode),
      CcOptimistic(hvacMode = mode), "${e.name} ${mode.replace('_', ' ')}")

  fun mediaPlayPause(e: CcEntity) = CcCall("media_player", "media_play_pause", e.id,
      optimistic = CcOptimistic(state = if (e.state == "playing") "paused" else "playing"), label = e.name)
  fun mediaNext(e: CcEntity) = CcCall("media_player", "media_next_track", e.id, label = e.name)
  fun mediaPrevious(e: CcEntity) = CcCall("media_player", "media_previous_track", e.id, label = e.name)
  fun mediaVolume(e: CcEntity, v: Float): CcCall {
    val level = (Math.round(v.coerceIn(0f, 1f) * 100) / 100.0)
    return CcCall("media_player", "volume_set", e.id, mapOf("volume_level" to level), CcOptimistic(volume = level.toFloat()), e.name)
  }
  fun mediaPower(e: CcEntity, on: Boolean) = CcCall("media_player", if (on) "turn_on" else "turn_off", e.id,
      optimistic = CcOptimistic(state = if (on) "on" else "off"), label = "${e.name} ${if (on) "on" else "off"}")

  /** Scenes and scripts stay in HA; the Portal only fires them. */
  fun run(e: CcEntity) = CcCall(e.domain, "turn_on", e.id, label = e.name)

  /**
   * Snapshot the members first so the scene can be undone (`scene.create`). Undo asks nothing, and an Undo still on
   * screen from a lamp runs it too, so only what is harmless to bring back is stored. Null when the scene has none of
   * that. [entities] is where a switch's name and class are looked up.
   */
  fun snapshot(members: List<String>, entities: Map<String, CcEntity> = emptyMap()): CcCall? = putBack(members, entities).takeIf { it.isNotEmpty() }?.let {
    CcCall("scene", "create", null, mapOf("scene_id" to UNDO_SCENE, "snapshot_entities" to it))
  }

  /** Those of [members] the Undo of a scene may bring back. */
  fun putBack(members: List<String>, entities: Map<String, CcEntity>): List<String> = members.filter { harmlessBack(it, entities) }

  /** A switch may drive a door or the water: one that nobody knows, or a group ([inGroup]) inside a group, stays out. */
  private fun harmlessBack(id: String, entities: Map<String, CcEntity>, inGroup: Boolean = false): Boolean {
    val domain = id.substringBefore('.')
    if (domain !in SWITCHES) return domain in HARMLESS_BACK
    val e = entities[id] ?: return false
    return !CcPolicy.namesOpening(e) && (e.members.isEmpty() || !inGroup && e.members.all { harmlessBack(it, entities, inGroup = true) })
  }

  fun undoScene() = CcCall("scene", "turn_on", "scene.$UNDO_SCENE", label = "Undone")

  fun alarm(e: CcEntity, mode: CcAlarmMode, code: String?): CcCall = CcCall("alarm_control_panel", mode.service, e.id,
      if (code.isNullOrEmpty()) emptyMap() else mapOf("code" to code), label = mode.label)

  /**
   * The call that puts [before] back after [call], for the 5 s Undo. Null where undo isn't safe or
   * meaningful (locks, garages, valves, switches that drive one, alarms, scenes and car commands have their own paths).
   * [entities] is where the members of a group are looked up.
   */
  fun undo(before: CcEntity, call: CcCall, entities: Map<String, CcEntity> = emptyMap()): CcCall? = if (call.guard != CcGuard.NONE) null else when (call.domain) {
    "light" -> if (!before.isOn) lightPower(before, false)
    else before.brightnessPct?.let { brightness(before, it) } ?: lightPower(before, true)
    "switch", "fan", "input_boolean" -> if (CcPolicy.plainOpening(before, entities) != null) null else if (call.service == "set_percentage") before.percentage?.let { fanSpeed(before, it) } else power(before, before.isOn)
    "cover" -> if (CcPolicy.knownToOpen(before, entities)) null else before.position?.let { coverPosition(before, it) }
    "climate" -> if (call.service == "set_temperature") before.targetTemp?.let { temperature(before, it) } else hvacMode(before, before.state)
    "media_player" -> if (call.service == "volume_set") before.volume?.let { mediaVolume(before, it) } else null
    else -> null
  }?.copy(label = "Undone")

  private fun format(t: Double) = if (t % 1.0 == 0.0) t.toInt().toString() else "%.1f".format(t)

  const val UNDO_SCENE = "hearthpane_undo"
  private val HARMLESS_BACK = setOf("light", "fan", "climate", "humidifier", "media_player")
  /** Harmless too, unless [CcPolicy.namesOpening]. */
  private val SWITCHES = setOf("switch", "input_boolean")
}

internal enum class CcAlarmMode(val service: String, val label: String, val feature: Int) {
  DISARM("alarm_disarm", "Disarmed", 0),
  HOME("alarm_arm_home", "Armed · Home", 1),
  AWAY("alarm_arm_away", "Armed · Away", 2),
  NIGHT("alarm_arm_night", "Armed · Night", 4),
  VACATION("alarm_arm_vacation", "Armed · Vacation", 32);

  companion object {
    /** Modes this panel offers (HA supported_features bits); disarm is always available. */
    fun offered(e: CcEntity): List<CcAlarmMode> =
        listOf(DISARM) + listOf(HOME, AWAY, NIGHT).filter { e.supportedFeatures and it.feature != 0 }
  }
}

/** Which actions ask first and what kids mode hides (pure; Portal-side only — see Feasibility). */
internal object CcPolicy {
  enum class Ask { NONE, CONFIRM, CAMERA_CONFIRM, PIN }

  /**
   * Whether [e] is a cover that lets people into the house: a garage, a gate or a motor-driven door, and one Home
   * Assistant gave no class but somebody called a garage ("Garagentor" too) or a gate. The one such rule: Control
   * Center, the phone page, remote actions and the Home Assistant page ([HaDashboardGuard]) all go by it. Blinds,
   * shades, curtains, shutters and windows never are, whatever they are called. Without a class only a name that says
   * so ("Garage window blind") is let off; in doubt it is a door.
   */
  fun houseOpening(e: CcEntity): Boolean {
    if (e.domain != "cover") return false
    val cls = e.deviceClass
    if (!cls.isNullOrEmpty()) return cls in HOUSE_OPENING_CLASSES
    val texts = listOf(e.id, e.name).map { it.lowercase() }
    fun says(text: String, words: Set<String>) = text.split(NON_LETTERS).any { it.removeSuffix("s") in words }
    val door = texts.any { says(it, DOOR_WORDS) }
    // Each by itself: a door's id isn't undone by a name like "Blind", nor the other way round.
    return texts.any { ("garage" in it || says(it, GATE_WORDS)) && (door || !says(it, WINDOW_COVERINGS)) }
  }

  /**
   * Whether moving the cover [e] may open the house: a [houseOpening], or a group of covers that holds one or a member
   * [entities] doesn't have, since that could be a door, or one that doesn't say what it is ([CcUnclear]).
   */
  fun opens(e: CcEntity, entities: Map<String, CcEntity>): Boolean =
      knownToOpen(e, entities) || e.domain == "cover" && CcUnclear.covers(e, entities).isNotEmpty()

  /** As [opens], without the covers that only don't say what they are. */
  fun knownToOpen(e: CcEntity, entities: Map<String, CcEntity>): Boolean =
      houseOpening(e) || e.domain == "cover" && holdsOpening(e, entities, setOf(e.id))

  /** No yes to the scene or group [e] counts for the next time. */
  fun asksEveryTime(e: CcEntity, entities: Map<String, CcEntity>): Boolean =
      if (e.domain == "scene" || e.domain == "script") sensitive(e, entities) else houseOpening(e) || holdsOpening(e, entities, setOf(e.id))

  /** A cover that says neither by its class nor by its name what it is, and isn't a group. */
  fun unclearCover(e: CcEntity): Boolean =
      e.domain == "cover" && e.deviceClass.isNullOrEmpty() && e.members.isEmpty() && words(e).none { it in WINDOW_COVERINGS }

  /** The id or name of the cover [e] has a door's word in it ("Front door"), which is no proof: but nobody's one yes settles it. */
  fun saysDoor(e: CcEntity): Boolean = words(e).any { it in OPENERS || "garage" in it }

  /** Whether moving [e] by itself may close or open a window. Only for what is said about one, never for a question. */
  fun mayMoveWindow(e: CcEntity): Boolean = when {
    e.domain == "cover" -> e.deviceClass == "window" || unclearCover(e) && !houseOpening(e)
    plain(e.id) -> words(e).let { all -> all.any { it in WINDOW_WORDS } && all.none { it in WINDOW_COVERINGS } } && says(e.name) != Says.HARMLESS
    else -> false
  }

  private fun words(e: CcEntity) = "${e.id} ${e.name}".lowercase().split(NON_LETTERS).map { it.removeSuffix("s") }

  private fun holdsOpening(e: CcEntity, entities: Map<String, CcEntity>, seen: Set<String>): Boolean =
      e.members.filter { it !in seen }.any { id ->
        val member = entities[id]
        when {
          id.startsWith("lock.") -> true
          member == null -> id.startsWith("cover.") || plain(id)
          else -> houseOpening(member) || plainOpening(member, entities) != null || holdsOpening(member, entities, seen + id)
        }
      }

  /** The kind whose rules and control page [e] gets: every [houseOpening] is treated as the garage. */
  fun controlKind(e: CcEntity): CcKind = if (houseOpening(e)) CcKind.GARAGE else CcKind.of(e)

  /** What a name or id says a plain switch drives; GARAGE by itself may be the room or its door. */
  private enum class Says { DOOR, LOCK, WATER, HARMLESS, CAMERA_MODE, GARAGE }

  /** A switch, helper or button: its domain doesn't tell what it drives. */
  fun plain(id: String): Boolean = id.substringBefore('.') in PLAIN_DOMAINS

  /**
   * What [e] drives when it is a switch, helper or button for a door, gate or garage (GARAGE), a lock or the water main,
   * itself or as a group ([entities] is where its members are looked up); else null. The one such rule: it asks, hides
   * in kids mode and has no Undo like the real thing, on every surface.
   */
  fun plainOpening(e: CcEntity, entities: Map<String, CcEntity> = emptyMap()): CcKind? =
      if (plain(e.id)) ownOpening(e) ?: openingInside(e, entities, setOf(e.id)) else null

  private fun openingInside(e: CcEntity, entities: Map<String, CcEntity>, seen: Set<String>): CcKind? =
      e.members.filter { plain(it) && it !in seen }.firstNotNullOfOrNull { id ->
        val member = entities[id] ?: CcEntity(id, "")
        ownOpening(member) ?: openingInside(member, entities, seen + id)
      }

  /** The class decides, then a name that is clear, then the id. A switch with a water id is the water whatever its name. */
  private fun ownOpening(e: CcEntity): CcKind? {
    val name = says(e.name)
    val id = says(e.id.substringAfter('.'))
    return when {
      e.deviceClass in HOUSE_OPENING_CLASSES -> CcKind.GARAGE
      says(e.deviceClass.orEmpty()) == Says.HARMLESS -> null
      name in DRIVES -> DRIVES[name]
      e.domain == "switch" && VALVE_HINTS.any { it in e.id } -> CcKind.VALVE
      name == Says.HARMLESS -> null
      id in DRIVES -> DRIVES[id]
      id == Says.HARMLESS || name == Says.CAMERA_MODE || id == Says.CAMERA_MODE -> null
      name == Says.GARAGE || id == Says.GARAGE -> CcKind.GARAGE
      else -> null
    }
  }

  /** A light, sound or sensor word beats the door's ("Front door light"). */
  private fun says(text: String): Says? {
    val words = text.lowercase().split(NON_LETTERS).filter { it.isNotEmpty() }.map { it.removeSuffix("s") }
    val joined = words.joinToString("_", "_", "_")
    val garage = words.any { "garage" in it }
    val door = words.any { it in OPENERS } || garage && "opener" in words
    return when {
      words.any { w -> w in HARMLESS_WORDS || LIGHT_ENDINGS.any { w.endsWith(it) } } -> Says.HARMLESS
      words.any { it in WINDOW_COVERINGS } && !(garage && door) -> Says.HARMLESS
      CAMERA_MODES.any { "_${it}_" in joined } && words.none { it in MOVERS } -> Says.CAMERA_MODE
      words.any { it in LOCK_WORDS } -> Says.LOCK
      door -> Says.DOOR
      WATER_MAINS.any { "_${it}_" in joined } || VALVE in words && (WATER in words || "main" in words) -> Says.WATER
      garage -> if (words.any { it in GARAGE_THINGS }) Says.HARMLESS else Says.GARAGE
      else -> null
    }
  }

  /** How "scenesSeen" holds a yes to the scene [id] while Home Assistant lists no members for it. */
  fun unlisted(id: String): String = UNLISTED + id

  /** The scene behind [key] when it is an [unlisted] one, else null. */
  fun unlistedScene(key: String): String? = if (key.startsWith(UNLISTED)) key.removePrefix(UNLISTED) else null

  /** What to remember once [scene] was let through. A [sensitive] one asks every time, so its yes is worth nothing later. */
  fun sceneYes(scene: CcEntity, entities: Map<String, CcEntity> = emptyMap()): String = when {
    scene.members.isNotEmpty() -> CcUnclear.yes(scene, entities) ?: scene.id
    scene.domain == "scene" && !sensitive(scene) -> unlisted(scene.id)
    else -> scene.id
  }

  /** What to remember once [call] on [e] was confirmed, outside kids mode; null when it asks again anyway. */
  fun yesTo(e: CcEntity, call: CcCall, entities: Map<String, CcEntity>): String? = when (call.domain) {
    "scene" -> sceneYes(e, entities)
    "cover" -> CcUnclear.yes(e, entities).takeIf { call.guard == CcGuard.NONE && call.service != "stop_cover" }
    else -> null
  }

  /** Whether an earlier yes can matter to [call]. Reading them touches preferences, so other calls don't. */
  fun remembers(e: CcEntity, call: CcCall): Boolean = call.domain == "scene" || call.domain == "cover" && e.members.isNotEmpty()

  /** The household said yes to exactly these unclear covers before. A child's Portal doesn't go by that. */
  private fun agreed(e: CcEntity, s: ControlCenterConfig.Settings, scenesSeen: Set<String>, entities: Map<String, CcEntity>): Boolean =
      !s.kids && CcUnclear.yes(e, entities).let { it != null && it in scenesSeen }

  /** [entities] is where the members of a scene or group are looked up ([CcUiState.sceneMembers]); a cover it lacks may be a door. */
  fun ask(e: CcEntity, call: CcCall, s: ControlCenterConfig.Settings, scenesSeen: Set<String> = emptySet(),
          entities: Map<String, CcEntity> = emptyMap()): Ask = when {
    // Unlocking the car and opening its frunk, trunk or charge port always ask, whatever the house settings say.
    call.guard == CcGuard.CONFIRM -> Ask.CONFIRM
    call.domain == "lock" && call.service == "unlock" -> if (s.askUnlock) Ask.CONFIRM else Ask.NONE
    // The car's trunk and charge port are doors to Home Assistant too; closing them ([CcGuard.VEHICLE]) never asks.
    call.domain == "cover" && call.guard == CcGuard.NONE && opens(e, entities) && call.service != "stop_cover" ->
      if (s.askGarage && !agreed(e, s, scenesSeen, entities)) Ask.CAMERA_CONFIRM else Ask.NONE
    call.domain == "valve" -> if (s.askValve) Ask.CONFIRM else Ask.NONE
    // Both ways: on and off don't tell which one opens.
    call.guard == CcGuard.NONE && plain(e.id) -> when (plainOpening(e, entities)) {
      CcKind.GARAGE -> if (s.askGarage) Ask.CAMERA_CONFIRM else Ask.NONE
      CcKind.LOCK -> if (s.askUnlock) Ask.CONFIRM else Ask.NONE
      CcKind.VALVE -> if (s.askValve) Ask.CONFIRM else Ask.NONE
      else -> Ask.NONE
    }
    call.domain == "alarm_control_panel" -> if (call.service == "alarm_disarm" || e.attrs["code_arm_required"] == true && e.codeFormat != null) Ask.PIN else Ask.NONE
    // A scene/script that arms, unlocks or opens something is a security action in disguise: it always asks.
    (call.domain == "scene" || call.domain == "script") && sensitive(e, entities) -> Ask.CONFIRM
    // Nobody can say what it changes: it asks once, whatever the settings say. Having run it before the question existed is no yes.
    call.domain == "scene" && call.service == "turn_on" && e.members.isEmpty() -> if (sceneYes(e) in scenesSeen) Ask.NONE else Ask.CONFIRM
    // A cover in it that may be a door asks once too, whatever the settings say.
    call.domain == "scene" && call.service == "turn_on" && CcUnclear.covers(e, entities).isNotEmpty() ->
      if (agreed(e, s, scenesSeen, entities)) Ask.NONE else Ask.CONFIRM
    call.domain == "scene" && call.service == "turn_on" && s.askScenes && e.id !in scenesSeen && e.members.size >= WHOLE_HOUSE -> Ask.CONFIRM
    else -> Ask.NONE
  }

  /**
   * The one gate every outgoing call passes ([ControlCenter.send] / [ControlCenter.runScene]):
   * null when [call] may go now, else why not. Hidden and read-only things never send; anything
   * that asks first sends only when [confirmed] (the household answered the modal or the PIN pad).
   * Sliders and dials send unconfirmed, so a future ask rule covers them too.
   * [scenesSeen] is read only where it [remembers]; [entities] as in [ask].
   */
  fun refusal(e: CcEntity?, call: CcCall, s: ControlCenterConfig.Settings, confirmed: Boolean,
              entities: Map<String, CcEntity> = emptyMap(), scenesSeen: () -> Set<String>): String? {
    if (call.guard != CcGuard.NONE && s.kids) return "kids mode · car is look only"
    if (e == null) {
      val asks = call.domain in ASKING_DOMAINS || call.guard == CcGuard.CONFIRM || call.entityId?.let { plainOpening(CcEntity(it, "")) } != null
      return if (confirmed && !s.kids || !asks) null else "unknown ${call.domain} entity"
    }
    if (hidden(e, s, entities)) return "hidden on this Portal"
    if (readOnly(e, s)) return "read-only on this Portal"
    if (keptFromKids(e, call, s, entities, scenesSeen)) return KIDS_SCENE
    if (confirmed) return null
    val ask = ask(e, call, s, if (remembers(e, call)) scenesSeen() else emptySet(), entities)
    return if (ask == Ask.NONE) null else "needs ${ask.name.lowercase()} first"
  }

  /**
   * A scene or script that touches something kids mode hides on this Portal is refused, not asked about: otherwise a
   * child's yes would open the door whose own tile is hidden. What a parent left visible may still be asked about.
   */
  private fun touchesHidden(e: CcEntity, s: ControlCenterConfig.Settings, entities: Map<String, CcEntity>): Boolean =
      s.kids && (e.domain == "scene" || e.domain == "script") && guardedKinds(e, entities).any { hiddenKind(it, null, s) }

  /** What the scene or script [e] may touch of the house's locks, doors, alarm and water: by its name, then by its members, those in groups too. */
  private fun guardedKinds(e: CcEntity, entities: Map<String, CcEntity>): Set<CcKind> {
    val words = "${e.id} ${e.name}".lowercase().split(NON_LETTERS).toSet()
    val named = words.mapNotNull { w ->
      when (w) {
        in LOCK_WORDS -> CcKind.LOCK
        "garage", "gate" -> CcKind.GARAGE
        VALVE -> CcKind.VALVE
        in SENSITIVE_WORDS -> CcKind.ALARM
        else -> null
      }
    }.toSet() + setOfNotNull(scriptOpening(e))
    val seen = mutableSetOf<String>()
    val left = ArrayDeque(e.members)
    var found = named
    while (left.isNotEmpty()) {
      val id = left.removeFirst()
      if (!seen.add(id)) continue
      val inside = entities[id]?.members.orEmpty()
      found = found + memberKinds(id, entities, inside.isEmpty())
      left.addAll(inside)
    }
    return found
  }

  /**
   * What the name or id of a script, or of a scene without a list (a hub's own), says it opens. There are no members to
   * go by, so it counts as a plain switch does ([plainOpening]), and any "door" in it counts too: it can do several
   * things, so a "light" beside it proves nothing.
   */
  private fun scriptOpening(e: CcEntity): CcKind? = when {
    e.domain != "script" && !(e.domain == "scene" && e.members.isEmpty()) -> null
    else -> ownOpening(e) ?: CcKind.GARAGE.takeIf { "${e.id} ${e.name}".lowercase().split(NON_LETTERS).any { it.removeSuffix("s") == "door" } }
  }

  /** As [sensitive] judges a member; a group without its list, or a switch or helper nobody has read, could be any of them. */
  private fun memberKinds(id: String, entities: Map<String, CcEntity>, noList: Boolean): Set<CcKind> = when (id.substringBefore('.')) {
    "lock" -> setOf(CcKind.LOCK)
    "alarm_control_panel" -> setOf(CcKind.ALARM)
    "valve" -> setOf(CcKind.VALVE)
    "group" -> if (noList) setOf(CcKind.LOCK, CcKind.GARAGE, CcKind.ALARM, CcKind.VALVE) else emptySet()
    "cover" -> if (id.startsWith("cover.garage") || entities[id]?.let { opens(it, entities) || CcUnclear.cover(it) } != false) setOf(CcKind.GARAGE) else emptySet()
    else -> if (plain(id) && id !in entities) setOf(CcKind.LOCK, CcKind.GARAGE, CcKind.VALVE)
        else setOfNotNull(entities[id]?.let { plainOpening(it, entities) })
  }

  /** Refused in kids mode whatever the answer to a question: [touchesHidden], or [unlistedFromKids]. */
  fun keptFromKids(e: CcEntity, call: CcCall, s: ControlCenterConfig.Settings, entities: Map<String, CcEntity> = emptyMap(),
                   scenesSeen: () -> Set<String>): Boolean = touchesHidden(e, s, entities) || unlistedFromKids(e, call, s, entities, scenesSeen)

  /**
   * In kids mode a scene without a member list that would ask is refused, not asked about: a child can't answer for
   * what nobody knows, and the yes would count on every surface. As on the Home Assistant page ([HaDashboardGuard]).
   */
  private fun unlistedFromKids(e: CcEntity, call: CcCall, s: ControlCenterConfig.Settings, entities: Map<String, CcEntity>,
                       scenesSeen: () -> Set<String>): Boolean =
      s.kids && call.domain == "scene" && e.members.isEmpty() && ask(e, call, s, scenesSeen(), entities) != Ask.NONE

  /** Hidden from this Portal entirely while in kids mode. Without [entities] a group of covers is judged by itself only. */
  fun hidden(e: CcEntity, s: ControlCenterConfig.Settings, entities: Map<String, CcEntity> = emptyMap()): Boolean =
      s.kids && hiddenKind(controlKind(e), e, s, entities)

  fun hiddenKind(kind: CcKind, e: CcEntity?, s: ControlCenterConfig.Settings, entities: Map<String, CcEntity> = emptyMap()): Boolean = when (kind) {
    CcKind.LOCK -> s.kidsHideLocks
    CcKind.GARAGE -> s.kidsHideGarage
    CcKind.ALARM -> s.kidsHideSecurity
    CcKind.CAMERA -> s.kidsHideCameras
    CcKind.VALVE -> s.kidsHideValve
    CcKind.COVER -> e != null && entities.isNotEmpty() && opens(e, entities) && s.kidsHideGarage
    else -> when (e?.let { plainOpening(it, entities) }) {
      CcKind.GARAGE -> s.kidsHideGarage
      CcKind.LOCK -> s.kidsHideLocks
      CcKind.VALVE -> s.kidsHideValve
      else -> false
    }
  }

  /** A switch or helper that drives the water main, handled as the valve. A button has no state to show. */
  fun valveSwitch(e: CcEntity): Boolean = (e.domain == "switch" || e.domain == "input_boolean") && plainOpening(e) == CcKind.VALVE

  /** Thermostats shown but not adjustable in kids mode when the parent chose so. */
  fun readOnly(e: CcEntity, s: ControlCenterConfig.Settings): Boolean = s.kids && e.domain == "climate" && s.kidsLockThermostat

  /** Screens kids mode removes from the rail. */
  fun screenHidden(screen: CcScreen, s: ControlCenterConfig.Settings): Boolean = s.kids && when (screen) {
    CcScreen.CAMERAS -> s.kidsHideCameras
    CcScreen.SECURITY -> s.kidsHideSecurity
    CcScreen.EDIT, CcScreen.SETTINGS -> true
    else -> false
  }

  /**
   * Names or members that mark a scene/script as touching security (alarm, locks, garage, doors, water). A cover among
   * the members is judged by [knownToOpen], as [entities] has it; one that isn't there could be a door, and a group
   * could hold one, so those count too (as on the Home Assistant page). A switch counts by [plainOpening]. An id that starts with "garage" always counts.
   * For a script, or a scene without a list, see [scriptOpening].
   */
  fun sensitive(e: CcEntity, entities: Map<String, CcEntity> = emptyMap()): Boolean {
    val words = "${e.id} ${e.name}".lowercase().split(NON_LETTERS).toSet()
    return words.any { it in SENSITIVE_WORDS } || scriptOpening(e) != null || e.members.any { m ->
      SENSITIVE_PREFIXES.any { m.startsWith(it) } || m.startsWith("cover.") && entities[m]?.let { knownToOpen(it, entities) } != false ||
          plainOpening(entities[m] ?: CcEntity(m, ""), entities) != null
    }
  }

  /** The id, name or class of [e], a switch or helper, points to a door, gate, garage, lock, the alarm or water. */
  fun namesOpening(e: CcEntity): Boolean = listOf(e.id, e.name, e.deviceClass.orEmpty()).map { it.lowercase() }.any { text ->
    "garage" in text || VALVE_HINTS.any { it in text } || text.split(NON_LETTERS).any { it in OPENING_WORDS || it.removeSuffix("s") in OPENING_WORDS }
  }

  /** Domains [ask] can stop: a call into one of these for an entity we don't know needs a confirmation. */
  private val ASKING_DOMAINS = setOf("lock", "cover", "valve", "alarm_control_panel", "scene", "script")
  private val HOUSE_OPENING_CLASSES = setOf("garage", "gate", "door")
  /** Not "shutter": a garage door can be one. */
  private val WINDOW_COVERINGS = setOf("blind", "shade", "curtain", "awning")
  private val WINDOW_WORDS = setOf("window", "skylight")
  private val GATE_WORDS = setOf("gate")
  private val OPENERS = GATE_WORDS + setOf("door", "tor", "garagentor")
  private val DOOR_WORDS = OPENERS + "roller"
  private val NON_LETTERS = Regex("[^a-z]+")
  private const val VALVE = "valve"
  private const val WATER = "water"
  private val LOCK_WORDS = setOf("lock", "unlock")
  private val SENSITIVE_WORDS = LOCK_WORDS + setOf("arm", "arming", "armed", "disarm", "alarm", "garage", "gate", VALVE,
      "security", "away")
  private val OPENING_WORDS = SENSITIVE_WORDS + DOOR_WORDS + HOUSE_OPENING_CLASSES + WATER
  private val SENSITIVE_PREFIXES = listOf("lock.", "alarm_control_panel.", "valve.", "group.", "cover.garage")

  /** A scene touching this many entities is "whole house" and gets a first-run preview. */
  const val WHOLE_HOUSE = 6
  const val KIDS_SCENE = "Not available in kids mode"
  private const val UNLISTED = "unlisted:"
  private val WATER_MAINS = listOf("${WATER}_main", "main_$WATER")
  private val VALVE_HINTS = WATER_MAINS + VALVE

  private val PLAIN_DOMAINS = setOf("switch", "input_boolean", "button", "input_button")
  private val DRIVES = mapOf(Says.DOOR to CcKind.GARAGE, Says.LOCK to CcKind.LOCK, Says.WATER to CcKind.VALVE)
  /** Without the plural "s". Not "buzzer": that one opens the door of a block of flats. */
  private val HARMLESS_WORDS = setOf("light", "lighting", "lamp", "lantern", "bulb", "led", "spot", "sconce",
      "chime", "bell", "doorbell", "siren", "sound", "noise", "music", "speaker", "volume", "radio", "tv",
      "camera", "cam", "snapshot", "picture", "photo", "image", "record", "recording", "motion", "detection", "detector", "sensor",
      "notification", "notify", "reminder", "alert", "identify", "restart", "reboot", "ping", "firmware", "update", "child",
      "heater", "heating", "fan", "humidifier", "dehumidifier", "fridge", "freezer", "oven", "dishwasher", "washer", "dryer", "vacuum")
  /** Switches of a camera called after its door. Weaker than the words above: next to one of [MOVERS], or over an id that says door, it asks. */
  private val CAMERA_MODES = listOf("detect", "privacy_mode", "hdr", "night_vision")
  private val MOVERS = LOCK_WORDS + setOf("opener", "open", "opening", "close", "closer", "closing", "relay", "motor", "remote", "trigger",
      VALVE, WATER)
  private val LIGHT_ENDINGS = listOf("light", "licht", "lampe", "leuchte", "beleuchtung")
  /** In the garage these are something of their own; a "Garage door plug" still drives the door. */
  private val GARAGE_THINGS = setOf("plug", "outlet", "socket", "charger", "charging", "compressor", "workbench", "tool", "router", "wifi",
      "printer", "pump", "computer", "ac", "hvac")
}

internal enum class CcScreen { MAP, CAMERAS, TESLA, ALERTS, SECURITY, EDIT, SETTINGS }
