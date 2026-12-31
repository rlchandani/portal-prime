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
import com.immortal.launcher.HaEntityLook.Service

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

  /**
   * What [decide] goes by: the household's settings, the big scenes confirmed once anywhere, the scenes without a member
   * list confirmed anywhere ([approves]), the car Control Center found, and the members of a scene or group that were
   * looked up without an answer ([unread]): each of those makes it ask.
   */
  data class Rules(val settings: ControlCenterConfig.Settings, val scenesSeen: Set<String> = emptySet(),
      val car: CcTeslaIds = CcTeslaIds.NONE, val approved: Set<String> = emptySet(),
      val unread: Set<String> = emptySet())

  /** [house] without what kids mode hides on this Portal. */
  fun visible(house: HaDashboardApi.House, s: ControlCenterConfig.Settings): HaDashboardApi.House =
      if (!s.kids) house else known(house).let { known ->
        house.copy(areas = house.areas.map { a ->
          val shown = a.details.filterNot { d ->
            CcPolicy.hidden(entity(d), s) || inside(d, known).any { CcPolicy.hidden(entity(known[it] ?: bare(it)), s) }
          }
          a.copy(entityIds = shown.map { it.entityId }, details = shown)
        })
      }

  /**
   * Everything that was read, with a tile or only inside a group. Of the latter only the kinds the rules can judge: a
   * script, a button or a `group.` stays something nobody knows, and asks.
   */
  private fun known(house: HaDashboardApi.House?): Map<String, HaDashboardApi.Detail> =
      (house?.members.orEmpty().filter { it.domain in JUDGED } + house?.areas.orEmpty().flatMap { it.details }).associateBy { it.entityId }

  /** [d] was read and still doesn't say whether it is a blind or a door. */
  fun unclear(d: HaDashboardApi.Detail): Boolean = CcUnclear.cover(listed(d))

  /** Everything the group of switches or covers [d] moves, groups in it included; empty for any other tile. */
  private fun inside(d: HaDashboardApi.Detail, known: Map<String, HaDashboardApi.Detail>): Set<String> {
    if (!CcPolicy.plain(d.entityId) && d.domain != "cover") return emptySet()
    var all = emptySet<String>()
    var next = d.members.orEmpty().toSet()
    while (next.isNotEmpty()) {
      all = all + next
      next = next.flatMap { known[it]?.members.orEmpty() }.toSet() - all
    }
    return all
  }

  /** Those of [inside] nobody could read and whose kind doesn't already say that they open nothing, as a lamp's does. */
  private fun unread(inside: Set<String>, known: Map<String, HaDashboardApi.Detail>): Set<String> =
      inside.filter { it !in known && (CcPolicy.plain(it) || it.substringBefore('.') !in HARMLESS) }.toSet()

  /** What becomes of [action] now, in [house] as last read. */
  fun decide(action: Action, house: HaDashboardApi.House?, r: Rules): Verdict = when (action) {
    is Action.Tap -> one(action, action.detail, deviceCall(action.detail, HaEntityLook.tapService(action.detail), r.car), house, r)
    is Action.Dim -> one(action, action.detail, deviceCall(action.detail, Service("light", "turn_on"), r.car), house, r)
    is Action.Temp -> one(action, action.detail, deviceCall(action.detail, Service("climate", "set_temperature"), r.car), house, r)
    is Action.AllOff -> allOff(action, house, r)
    is Action.Scene -> scene(action, house, r)
  }

  private fun one(action: Action, d: HaDashboardApi.Detail, call: CcCall, house: HaDashboardApi.House?, r: Rules): Verdict {
    if (forbidden(d, call, r.settings)) return Verdict.Refuse(KIDS)
    val read = house?.areas?.firstNotNullOfOrNull { a -> a.details.firstOrNull { it.entityId == d.entityId } }
    if (read == null || !takesTap(read, r.car) || !takesTap(d, r.car))
      return Verdict.Refuse("Home Assistant can't reach ${d.friendlyName} right now")
    val e = entity(d)
    val ask = CcPolicy.ask(e, call, r.settings)
    val known = known(house)
    val inside = inside(read, known)
    if (ask == CcPolicy.Ask.NONE && action is Action.Tap && inside.isNotEmpty())
      return group(action, inside.toList(), known, r.copy(unread = r.unread + unread(inside, known)))
    return if (ask == CcPolicy.Ask.NONE) Verdict.Send(action) else Verdict.Ask(question(action, e, call, ask, r.car))
  }

  /** Kids mode keeps [call] on [d] from this Portal. The one such rule for tiles, "All off" and the members of a scene. */
  private fun forbidden(d: HaDashboardApi.Detail, call: CcCall, s: ControlCenterConfig.Settings): Boolean {
    val e = entity(d)
    return CcPolicy.hidden(e, s) || CcPolicy.readOnly(e, s) || s.kids && call.guard != CcGuard.NONE
  }

  /**
   * A lock, a garage, gate or door, a part of the car, the water or the alarm: [d]'s own tile would ask before the
   * riskier of the things it can do. Asked with every question on, since a household that wants one tap on the door
   * itself didn't say so for everything that touches it.
   */
  fun guarded(d: HaDashboardApi.Detail, car: CcTeslaIds): Boolean =
      CcPolicy.ask(entity(d), riskyCall(d, car), ControlCenterConfig.Settings()) != CcPolicy.Ask.NONE

  /** Kids mode keeps [d] from this Portal whatever its state, the car's switches included. */
  fun keptAway(d: HaDashboardApi.Detail, r: Rules): Boolean = forbidden(d, riskyCall(d, r.car), r.settings)

  private fun riskyCall(d: HaDashboardApi.Detail, car: CcTeslaIds): CcCall = deviceCall(d, Service(d.domain, when (d.domain) {
    "lock" -> "unlock"
    "cover" -> "open_cover"
    "valve" -> "open_valve"
    "alarm_control_panel" -> "alarm_disarm"
    else -> "turn_off"
  }), car)

  /**
   * Whether the tile acts at all. Without contact none does. In state "unknown" doors, locks and the water don't: nobody
   * could say what the tap would do (a button is "unknown" until its first press, and does one thing only). Radio blinds and lamps without feedback are always "unknown" and still work.
   */
  fun takesTap(d: HaDashboardApi.Detail, car: CcTeslaIds = CcTeslaIds.NONE): Boolean =
      HaEntityLook.reachable(d) && !(HaEntityLook.unknown(d) && d.domain !in BUTTONS && guarded(d, car))

  private fun question(action: Action, e: CcEntity, call: CcCall, ask: CcPolicy.Ask, car: CcTeslaIds,
      entities: Map<String, CcEntity> = emptyMap()): Question {
    val (title, text, confirm) = CcPhonePolicy.prompt(e, call, ask, if (e.id in car.car.values) car.label else "the car", entities)
    return Question(action, title, text, confirm)
  }

  /** As below, and a group that holds a door, or something nobody knows, counts as one that asks. */
  private fun allOff(action: Action.AllOff, house: HaDashboardApi.House?, r: Rules): Verdict {
    val known = known(house)
    val groups = action.details.filter { d ->
      inside(d, known).let { all -> unread(all, known).isNotEmpty() || all.any { id -> known[id]?.let { guarded(it, r.car) || unclear(it) } == true } }
    }
    if (groups.isEmpty()) return allOff(action, r)
    if (r.settings.kids) return action.copy(details = action.details - groups.toSet())
        .let { if (it.details.isEmpty()) Verdict.Refuse(KIDS) else allOff(it, r) }
    return offQuestion(action, action.details.filter {
      it in groups || CcPolicy.ask(entity(it), deviceCall(it, Service(it.domain, "turn_off"), r.car), r.settings) != CcPolicy.Ask.NONE
    })
  }

  private fun offQuestion(action: Action.AllOff, asking: List<HaDashboardApi.Detail>) =
      Verdict.Ask(Question(action, "Turn off everything in ${action.roomName}?",
          "That includes ${asking.joinToString { it.friendlyName }}.", "Turn off"))

  /** "All off" takes switches too; one that asks by itself makes the whole button ask. Kids mode leaves out what it hides. */
  private fun allOff(action: Action.AllOff, r: Rules): Verdict {
    val s = r.settings
    fun off(d: HaDashboardApi.Detail) = deviceCall(d, Service(d.domain, "turn_off"), r.car)
    val shown = action.copy(details = action.details.filterNot { forbidden(it, off(it), s) })
    if (shown.details.isEmpty() && action.details.isNotEmpty()) return Verdict.Refuse(KIDS)
    val asking = shown.details.filter { CcPolicy.ask(entity(it), off(it), s) != CcPolicy.Ask.NONE }
    if (asking.isEmpty()) return Verdict.Send(shown)
    return offQuestion(shown, asking)
  }

  /**
   * A scene is judged by its members, each by the rule of its own tile: one that is [guarded] makes the scene ask every
   * time, and so does one that nobody knows (a cover in no room, a group). Many harmless ones ask once, as in Control
   * Center, and so does a scene without a member list (a hub's own). In kids mode a scene that would ask doesn't run, nor one that
   * touches what kids mode keeps away. Covers that may be a door ask once ([CcUnclear]).
   */
  private fun scene(action: Action.Scene, house: HaDashboardApi.House?, r: Rules): Verdict {
    val read = house?.scenes?.firstOrNull { it.id == action.id }
    val ids = if (read != null) read.members else action.members
    val now = action.copy(members = ids, yes = null)
    val known = known(house)
    val inside = ids.orEmpty().mapNotNull { known[it] }.flatMap { inside(it, known) }.toSet()
    val members = (ids.orEmpty() + inside).distinct().map { known[it] ?: bare(it) }
    if (members.any { forbidden(it, riskyCall(it, r.car), r.settings) }) return Verdict.Refuse(KIDS)
    val unread = r.unread + unread(inside, known)
    val asking = members.filter { guarded(it, r.car) || it.entityId in unread || it.domain == "group" ||
        it.domain == "cover" && it.entityId !in known }
    val e = CcEntity(action.id, "", mapOf("friendly_name" to action.name, "entity_id" to ids.orEmpty()))
    val call = CcCalls.run(e)
    val seen = r.scenesSeen + r.approved.map(CcPolicy::unlisted)
    val entities = known.mapValues { listed(it.value) }
    if (asking.isEmpty() && CcPolicy.ask(e, call, r.settings, seen, entities) == CcPolicy.Ask.NONE)
      // Nothing known in it is kept away, so what is left is a switch or helper nobody could read, as in Control Center.
      return if (CcPolicy.keptFromKids(e, call, r.settings, entities) { seen }) Verdict.Refuse("Home Assistant can't reach everything in ${action.name} right now")
          else Verdict.Send(now)
    if (r.settings.kids) return Verdict.Refuse(KIDS)
    if (asking.isNotEmpty()) return Verdict.Ask(question(now, e, call, CcPolicy.Ask.CONFIRM, r.car, entities)
        .copy(text = touches(asking + members.filter { it.entityId in known && it !in asking && unclear(it) }, known)))
    val plain = question(now.copy(yes = CcUnclear.yes(e, entities)), e, call, CcPolicy.Ask.CONFIRM, r.car, entities)
    return Verdict.Ask(when {
      ids.isNullOrEmpty() && !CcPolicy.sensitive(e) -> plain.copy(text = "This page can't see what it controls. It asks only once.")
      else -> plain
    })
  }

  /** A yes to [action] is a yes to "This page can't see what it controls", remembered for every surface ([CcPolicy.sceneYes]). */
  fun approves(action: Action.Scene): Boolean = action.members.isNullOrEmpty() &&
      !CcPolicy.sensitive(CcEntity(action.id, "", mapOf("friendly_name" to action.name)))

  /**
   * A tap on a group switches everything in it: a lock, a door, a cover nobody knows, another group or anything else
   * that isn't plainly harmless asks every time, and so does one without a member list. A cover that doesn't say what
   * it is asks once ([CcUnclear]). [known]: the members Home
   * Assistant told about.
   */
  fun group(action: Action.Tap, members: List<String>?, known: Map<String, HaDashboardApi.Detail>, r: Rules): Verdict {
    val all = members.orEmpty().map { known[it] ?: bare(it) }
    if (all.any { forbidden(it, riskyCall(it, r.car), r.settings) }) return Verdict.Refuse(KIDS)
    val asking = all.filter { guarded(it, r.car) || it.entityId in r.unread ||
        it.domain !in HARMLESS && !(it.domain == "cover" && it.entityId in known) }
    val unclear = all.filter { it.entityId in known && it !in asking && unclear(it) }
    val e = entity(action.detail).let { it.copy(attrs = it.attrs + ("entity_id" to members.orEmpty())) }
    val entities = known.mapValues { listed(it.value) }
    val yes = if (asking.isEmpty()) CcUnclear.yes(e, entities) else null
    if (members != null && asking.isEmpty() && (unclear.isEmpty() || !r.settings.kids && yes != null && yes in r.scenesSeen))
      return Verdict.Send(action)
    if (r.settings.kids) return Verdict.Refuse(KIDS)
    val verb = when {
      action.detail.domain == "cover" -> if (HaEntityLook.isActive(action.detail)) "Close" else "Open"
      action.detail.state == "on" -> "Turn off"
      action.detail.state == "off" -> "Turn on"
      else -> "Switch"
    }
    return Verdict.Ask(Question(action.copy(yes = yes), "$verb ${action.detail.friendlyName}?", when {
      asking.isNotEmpty() -> touches(asking + unclear, known)
      else -> CcUnclear.question(e, entities, once = true) ?: "This page can't see what it controls."
    }, verb))
  }

  /** What a script does can't be read, so only its name can make it ask. One that runs is just stopped. */
  fun script(action: Action.Tap, r: Rules): Verdict {
    if (action.detail.state == "on" || !namesDoor(action.detail)) return Verdict.Send(action)
    if (r.settings.kids) return Verdict.Refuse(KIDS)
    return Verdict.Ask(Question(action, "Run ${action.detail.friendlyName}?", "It may change locks, doors or the alarm.", "Run"))
  }

  /** The script [d] is named after a lock, a door or the alarm. */
  fun namesDoor(d: HaDashboardApi.Detail): Boolean = CcPolicy.sensitive(entity(d))

  /** As below; what nobody could read isn't counted among the doors that are [known]: "This also opens or closes Porch. 2 more couldn't be checked." */
  private fun touches(asking: List<HaDashboardApi.Detail>, known: Map<String, HaDashboardApi.Detail>): String {
    val (unread, sure) = asking.partition { it.entityId !in known && !namesItself(it) }
    return if (unread.isEmpty() || sure.isEmpty()) touches(asking) else "${touches(sure)} ${unread.size} more couldn't be checked."
  }

  /** The id alone says what [d] is: a lock, the water, the alarm, "cover.garage". */
  private fun namesItself(d: HaDashboardApi.Detail): Boolean = when {
    d.domain == "cover" -> CcPolicy.houseOpening(entity(d))
    CcPolicy.plain(d.entityId) -> CcPolicy.plainOpening(entity(d)) != null
    else -> d.domain in JUDGED
  }

  /**
   * "This also controls the water and opens or closes Porch and Side." Each verb is said once, with everything it is
   * about: locks, the water and the alarm first and all of them, then doors, at least one. Home Assistant doesn't tell which way.
   */
  private fun touches(asking: List<HaDashboardApi.Detail>): String {
    val all = asking.map(::moved).distinct().sortedBy { (verb, _) -> FIRST.indexOf(verb).let { if (it < 0) FIRST.size else it } }
    val named = maxOf(NAMED, all.count { it.first in FIRST && it.first != OPENS } + 1)
    val more = all.size - named
    val said = all.take(named).groupBy({ it.first }, { it.second }).map { (verb, names) ->
      listOfNotNull(verb, names.filterNotNull().takeIf { it.isNotEmpty() }?.let { if (more > 0) it.joinToString(", ") else joinAnd(it) }).joinToString(" ")
    }
    return if (more > 0) "This also ${said.joinToString(", ")} and $more more." else "This also ${said.joinToString(" and ")}."
  }

  private fun joinAnd(names: List<String>): String =
      if (names.size == 1) names[0] else "${names.dropLast(1).joinToString(", ")} and ${names.last()}"

  /** What happens to [d], and its name where the house has more than one. A switch without a [CcPolicy.plainOpening] is here because nobody could read it. */
  private fun moved(d: HaDashboardApi.Detail): Pair<String, String?> {
    val drives = CcPolicy.plainOpening(entity(d))
    return when {
      drives == CcKind.GARAGE || drives == null && d.domain == "cover" -> OPENS to d.friendlyName
      drives == CcKind.LOCK || drives == null && d.domain == "lock" -> LOCKS to d.friendlyName
      drives == CcKind.VALVE || drives == null && d.domain == "valve" -> WATER to null
      drives == null && d.domain == "alarm_control_panel" -> ALARM to null
      else -> "changes" to d.friendlyName
    }
  }

  /** A scene's member that is in no room: only its id is known. */
  private fun bare(id: String) = HaDashboardApi.Detail(entityId = id, domain = id.substringBefore('.', ""),
      friendlyName = CcEntity.prettyId(id), state = "unknown", brightnessPct = null, currentTemp = null, targetTemp = null,
      hvacAction = null, mediaTitle = null, mediaArtist = null, unit = "")

  /** The tile as Control Center's rules read it. */
  fun entity(d: HaDashboardApi.Detail): CcEntity = CcEntity(d.entityId, d.state,
      mapOf("friendly_name" to d.friendlyName, "device_class" to d.deviceClass))

  /** As above, with what is in it: a group of covers without its list would look like a cover nobody knows anything about. */
  private fun listed(d: HaDashboardApi.Detail): CcEntity =
      entity(d).let { if (d.members.isNullOrEmpty()) it else it.copy(attrs = it.attrs + ("entity_id" to d.members)) }

  /** [s] on [d] as the rules read it, with Control Center's guard when it is the car's. */
  private fun deviceCall(d: HaDashboardApi.Detail, s: Service, car: CcTeslaIds): CcCall {
    val (domain, service) = s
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
        "lock" -> CcCarRole.LOCK.takeIf { namesCar(d) }
        "switch" -> CAR_SWITCHES.firstOrNull { (word, _) -> word.containsMatchIn(words(d)) }?.second?.takeIf { namesCar(d) }
        else -> null
      }

  private fun words(d: HaDashboardApi.Detail) = "${d.entityId} ${d.friendlyName}".lowercase()

  private fun namesCar(d: HaDashboardApi.Detail) = "tesla" in d.entityId || CAR_WORDS.containsMatchIn(words(d))

  /** Whether the platform must be kept from repeating [action] by itself: anything that was asked, and every door. */
  fun once(action: Action, asked: Boolean): Boolean =
      asked || action is Action.Tap && (action.detail.domain == "lock" || action.detail.domain == "cover" ||
          CcPolicy.plainOpening(entity(action.detail)) != null)

  /** The refusal that is kids mode's; every other one is about contact. */
  const val KIDS = "Not available in kids mode"
  /** In a group these are switched without a question, unless [guarded] says otherwise. */
  private val HARMLESS = setOf("light", "switch", "fan", "input_boolean", "media_player", "climate", "humidifier", "sensor",
      "binary_sensor", "person", "device_tracker")
  /** Name and class of these tell whether they open something, or they are [guarded] anyway. */
  private val JUDGED = HARMLESS + setOf("cover", "lock", "valve", "alarm_control_panel")
  private val BUTTONS = setOf("button", "input_button")
  /** So many things are named in a scene's question. */
  private const val NAMED = 3
  private const val LOCKS = "locks or unlocks"
  private const val OPENS = "opens or closes"
  private const val WATER = "controls the water"
  private const val ALARM = "changes the alarm"
  /** What must not end up in "and 1 more". */
  private val FIRST = listOf(LOCKS, WATER, ALARM, OPENS)
  /** Whole words, with "_" between words as in ids: never "card" or "cargo". */
  private val CAR_WORDS = Regex("(?<![a-z0-9])(car|vehicle|tesla|model[ _-]?[3ysx])(?![a-z0-9])")
  private val CAR_SWITCHES = listOf(Regex("(?<![a-z])sentry(?![a-z])") to CcCarRole.SENTRY,
      Regex("(?<![a-z])(charge|charger|charging)(?![a-z])") to CcCarRole.CHARGE_SWITCH)
  private val CAR_COVERS = listOf("frunk" to CcCarRole.FRUNK, "trunk" to CcCarRole.TRUNK, "charge_port" to CcCarRole.CHARGE_PORT)
}

/** The second half of a double tap lands on the question it opened: it must not answer it. [now] never jumps, in ms. */
internal class QuestionTaps(private val now: () -> Long) {
  /** When the question was first on the screen; null until then. */
  private var shownAt: Long? = null
  fun asked() { shownAt = null }
  fun shown() { if (shownAt == null) shownAt = now() }
  fun tooSoon(): Boolean = shownAt.let { it == null || now() - it < HaDashboardGate.DOUBLE_TAP_MS }
}

/**
 * Every action of the dashboard passes here, "Try again" included. Nothing is sent and no tile changes while
 * [question] is open. Main thread only; [now] is a clock that never jumps, in ms. [send] gets whether it was asked.
 */
internal class HaDashboardGate(
    private val decide: (Action) -> HaDashboardGuard.Verdict,
    now: () -> Long,
    private val send: (Action, Boolean) -> Unit,
    private val refuse: (String) -> Unit,
) {
  var question by mutableStateOf<HaDashboardGuard.Question?>(null)
    private set
  private val taps = QuestionTaps(now)

  fun request(action: Action) = when (val v = decide(action)) {
    is HaDashboardGuard.Verdict.Send -> { question = null; send(v.action, false) }
    is HaDashboardGuard.Verdict.Refuse -> { question = null; refuse(v.text) }
    is HaDashboardGuard.Verdict.Ask -> ask(v.question)
  }

  /** The card with [q] was drawn. */
  fun shown(q: HaDashboardGuard.Question) { if (question == q) taps.shown() }

  /**
   * Yes to [asked]: sends what is right now, once. If the rules or the devices changed meanwhile so that the question
   * would be another one, that one is asked instead.
   */
  fun confirm(asked: HaDashboardGuard.Question) {
    if (question != asked || taps.tooSoon()) return
    when (val v = decide(asked.action)) {
      is HaDashboardGuard.Verdict.Refuse -> { question = null; refuse(v.text) }
      is HaDashboardGuard.Verdict.Send -> { question = null; send(v.action, true) }
      is HaDashboardGuard.Verdict.Ask ->
        if (v.question == asked) { question = null; send(v.question.action, true) } else ask(v.question)
    }
  }

  /** Cancel, Back or a tap beside the card. */
  fun cancel() { if (!taps.tooSoon()) question = null }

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
    taps.asked()
    question = q
  }

  companion object { const val DOUBLE_TAP_MS = 400L }
}
