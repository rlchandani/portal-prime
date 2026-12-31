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
import com.immortal.launcher.HaDashboardGuard.Verdict
import com.immortal.launcher.HaDashboardSession.Action
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Taps on Home's Home Assistant card. A garage, gate or house door, the water, and a scene or group that touches one ask
 * first, by the rules and in the words of the Home Assistant page ([HaDashboardGuard], [HaDashboardGate]); everything
 * else goes at once. Main thread only. [lookMs]: so long a tap waits for what must be read before it can be judged.
 */
internal class HaCardTaps(private val port: Port, private val lookMs: Long = LOOK_MS,
    private val pause: suspend (Long) -> Unit = { delay(it) }) {
  /** What the card gives and does. */
  interface Port {
    val truth: HaTileTruth
    fun rules(): HaDashboardGuard.Rules
    /** A clock that never jumps, in ms. */
    fun now(): Long
    /** [id] as Control Center has it; null when it doesn't. */
    fun known(id: String): CcEntity?
    /** Asks Home Assistant; [got] gets what was read as it comes in, on the main thread. What can't be read is left out. */
    suspend fun look(ids: List<String>, got: (List<HaClient.EntityState>) -> Unit)
    fun start(work: suspend () -> Unit): Job
    /** [HaTileRunner.tap] */
    fun tap(id: String, to: HaAim?)
    /** [HaTileRunner.refuse] */
    fun refuse(id: String, kids: Boolean)
    /** The household said yes to [action]. */
    fun agreed(action: Action)
    /** The covers [ids] were read and are doors: [ControlCenterConfig.forgetYes]. */
    fun doors(ids: Set<String>)
  }

  /** The tile the open question, or the last tap, is about. */
  private var tapped = ""
  /** The tiles whose tap still waits for what must be read first; they take no other tap from the first moment on. */
  var looking = emptySet<String>()
    private set
  private var lookups: Map<String, Job> = emptyMap()
  /** Those of [looking] that have waited for [SAY_MS]: only they say "Sending…", so a short wait doesn't flicker. */
  private var saying by mutableStateOf(emptySet<String>())
  private var sayings: Map<String, Job> = emptyMap()
  /** By tile: what was read for its last tap, itself or members that neither a tile nor Control Center knows. */
  private var found: Map<String, Map<String, HaClient.EntityState>> = emptyMap()
  private val gate = HaDashboardGate(decide = ::decide, now = port::now, send = ::send,
      refuse = { port.refuse(tapped, it == HaDashboardGuard.KIDS) })

  val question: HaDashboardGuard.Question? get() = gate.question

  fun tap(id: String) {
    if (id in looking) return
    found = found + (id to emptyMap())
    if (unread(id).isEmpty()) return judge(id)
    looking = looking + id
    sayings = sayings + (id to port.start {
      pause(SAY_MS)
      saying = saying + id
    })
    lookups = lookups + (id to port.start {
      lookUp(id)
      currentCoroutineContext().ensureActive()
      sayings[id]?.cancel()
      sayings = sayings - id
      saying = saying - id
      lookups = lookups - id
      looking = looking - id
      judge(id)
    })
  }

  /** What the tile [id] shows, [view] being what is known about it. */
  fun view(id: String, view: HaTileTruth.View): HaTileTruth.View =
      if (id in saying) view.copy(status = HaTileTruth.SENDING, on = false, failed = false) else view

  private fun judge(id: String) {
    sawDoors(contents(id).orEmpty().mapNotNull { member(it, id)?.detail })
    val action = action(id)
    // The first yes is still on its way: asking again now could only send it twice.
    if (port.truth.busy(id) && decide(action) is Verdict.Ask) return
    tapped = id
    gate.request(action)
    // What another tile's tap finds out later must not replace or close this question.
    if (question != null) {
      val dropped = looking
      forgetLookups()
      dropped.forEach { port.refuse(it, false) }
    }
  }

  private fun sawDoors(read: List<HaDashboardApi.Detail>) {
    CcUnclear.doors(read.map(HaDashboardGuard::entity)).takeIf { it.isNotEmpty() }?.let(port::doors)
  }

  private fun forgetLookups() {
    (lookups.values + sayings.values).forEach { it.cancel() }
    sayings = emptyMap()
    saying = emptySet()
    lookups = emptyMap()
    looking = emptySet()
  }

  fun shown(q: HaDashboardGuard.Question) = gate.shown(q)
  fun confirm(q: HaDashboardGuard.Question) = gate.confirm(q)
  fun cancel() = gate.cancel()
  fun recheck() = gate.recheck()

  /** The card went away: no answer is no, and a tap that is still being looked up is forgotten. */
  fun dismiss() {
    forgetLookups()
    gate.dismiss()
  }

  /** Something a tap on a tile changes, and what is in it when it is a group of its own. */
  private class Member(detail: HaDashboardApi.Detail, val members: List<String>) {
    /** A group of covers says so, or it would look like a cover nobody knows anything about. */
    val detail = if (members.isNotEmpty() && HaTileTruth.isCover(detail.entityId)) detail.copy(members = members) else detail
  }

  /** [id] as the card has it, or as it was read for the tap on [tile]. */
  private fun last(id: String, tile: String = id): HaClient.EntityState? = port.truth.last(id) ?: found[tile]?.get(id)

  /** [id] as Control Center has it; null for what only its registry lists, without a state or a group's members. */
  private fun known(id: String): CcEntity? = port.known(id)?.takeUnless {
    it.state.isEmpty() || (isGroup(id) || HaTileTruth.isScene(id)) && it.members.isEmpty()
  }

  private fun member(id: String, tile: String): Member? = known(id)?.let { Member(detail(it), it.members) }
      ?: last(id, tile)?.let { Member(detail(id, it), it.members.orEmpty()) }

  /** Everything [tile] changes, with what is inside its groups of covers and switches; null when it lists nothing. */
  private fun contents(tile: String): List<String>? {
    var next = last(tile)?.members ?: return null
    var all = emptyList<String>()
    while (next.isNotEmpty()) {
      val more = next.distinct() - all.toSet()
      all = all + more
      next = more.filter(::mayHide).flatMap { member(it, tile)?.members.orEmpty() }
    }
    return all
  }

  /**
   * What must be read before a tap on [tile] can be judged: itself, and the covers, switches and groups in it nobody
   * knows. Stopping what moves doesn't wait for that, except in kids mode, where it may be kept away.
   */
  private fun unread(tile: String): List<String> = when {
    readsFirst(tile) && last(tile) == null -> listOf(tile)
    moving(detail(tile, last(tile))) && !port.rules().settings.kids -> emptyList()
    HaTileTruth.isScene(tile) || isGroup(tile) || mayHide(tile) -> contents(tile).orEmpty().filter {
      (mayHide(it) || isGroup(it) || HaTileTruth.isScene(it)) && member(it, tile) == null
    }
    else -> emptyList()
  }

  /** The tile, then what is in it, each id once and [lookMs] for all of it. What isn't there by then stays unknown. */
  private suspend fun lookUp(tile: String) {
    withTimeoutOrNull(lookMs) {
      var tried = emptySet<String>()
      var ids = unread(tile)
      while (ids.isNotEmpty()) {
        tried = tried + ids
        read(tile, ids)
        ids = unread(tile).filter { it !in tried }
      }
    }
  }

  /**
   * A request can't be stopped halfway, so it has a job of its own: only the waiting ends, and a late answer is lost.
   * What came before that counts, so a question isn't about what is known to be harmless.
   */
  private suspend fun read(tile: String, ids: List<String>) {
    val all = CompletableDeferred<Unit>()
    var waiting = true
    val request = port.start {
      port.look(ids) { some ->
        sawDoors(some.map { detail(it.entityId, it) })
        if (waiting) found = found + (tile to found[tile].orEmpty() + some.associateBy { it.entityId })
      }
      all.complete(Unit)
    }
    try { all.await() } finally {
      waiting = false
      request.cancel()
    }
  }

  private fun action(id: String): Action = last(id).let {
    if (HaTileTruth.isScene(id)) Action.Scene(id, it?.friendlyName ?: id, it?.members) else Action.Tap(detail(id, it))
  }

  private fun decide(action: Action): Verdict {
    val rules = port.rules()
    val tile = when (action) {
      is Action.Scene -> action.id
      is Action.Tap -> action.detail.entityId
      else -> return Verdict.Refuse("") // the card has no other taps
    }
    if (readsFirst(tile) && last(tile) == null) return Verdict.Refuse("")
    val ids = contents(tile)
    val known = ids.orEmpty().mapNotNull { member(it, tile)?.detail }
    val unread = ids.orEmpty().filter { CcPolicy.plain(it) && member(it, tile) == null }.toSet()
    // Kids mode asks nothing; what it does about these is below.
    val r = if (rules.settings.kids) rules else rules.copy(unread = unread)
    val verdict = when {
      action is Action.Scene -> HaDashboardGuard.decide(action.copy(members = ids), house(known), r)
      action !is Action.Tap -> Verdict.Refuse("")
      isGroup(tile) -> HaDashboardGuard.group(action, ids, known.associateBy { it.entityId }, r)
      action.detail.domain == "script" -> HaDashboardGuard.script(action, r)
      else -> device(action, r).let {
        val now = detail(tile, last(tile))
        // A group of covers or switches that looks harmless is as harmless as what is in it. Stopping it never asks.
        if (it !is Verdict.Send || ids == null || !mayHide(tile) || moving(now) && !r.settings.kids || HaDashboardGuard.guarded(now, r.car)) it
        else HaDashboardGuard.group(action, ids, known.associateBy { d -> d.entityId }, r)
      }
    }
    // In kids mode a switch nobody could read may be one that is kept away.
    return if (r.settings.kids && verdict is Verdict.Send && unread.isNotEmpty()) Verdict.Refuse("") else verdict
  }

  private fun device(action: Action.Tap, r: HaDashboardGuard.Rules): Verdict {
    val id = action.detail.entityId
    val last = last(id)
    val now = detail(id, last)
    if (HaDashboardGuard.keptAway(now, r)) return Verdict.Refuse(HaDashboardGuard.KIDS)
    // The tile itself refuses a lock.
    if (HaTileTruth.isLock(id)) return Verdict.Send(action)
    // Without an answer nobody can tell a blind from the front door.
    if (last == null && HaTileTruth.moves(id)) return Verdict.Refuse("")
    // Stopping a door never asks.
    if (!HaDashboardGuard.guarded(now, r.car) || moving(now)) return Verdict.Send(action)
    return HaDashboardGuard.decide(action, house(listOf(now)), r)
  }

  private fun send(action: Action, asked: Boolean) {
    if (asked) port.agreed(action)
    when (action) {
      is Action.Scene -> port.tap(action.id, null)
      is Action.Tap -> port.tap(action.detail.entityId, aim(action.detail, asked))
      else -> Unit
    }
  }

  /**
   * A tap does what was judged: a door goes the way the tile or the question said, or stops, and a script named after a
   * lock or door is only ever stopped without a question. What wasn't asked about otherwise is turned round.
   */
  private fun aim(d: HaDashboardApi.Detail, asked: Boolean): HaAim? {
    val door = HaTileTruth.moves(d.entityId) && HaDashboardGuard.guarded(d, port.rules().car)
    val script = d.domain == "script" && HaDashboardGuard.namesDoor(d)
    return when {
      moving(d) && (door || holdsDoor(d.entityId)) -> HaAim.STOP
      script -> if (d.state == "on") HaAim.OFF else HaAim.ON
      !door && !asked -> null
      isGroup(d.entityId) -> when (d.state) { "on" -> HaAim.OFF; "off" -> HaAim.ON; else -> null }
      HaEntityLook.tapService(d).service in STARTS -> HaAim.ON
      else -> HaAim.OFF
    }
  }

  /** A door, or a cover nobody could read or that doesn't say what it is, is in the group [tile]. */
  private fun holdsDoor(tile: String): Boolean = contents(tile).orEmpty().any { id ->
    HaTileTruth.isCover(id) && member(id, tile)?.let { HaDashboardGuard.guarded(it.detail, port.rules().car) || HaDashboardGuard.unclear(it.detail) } != false
  }

  companion object {
    private val MOVING = setOf("opening", "closing")
    private val STARTS = setOf("open_cover", "open_valve", "turn_on")

    /** Kids mode keeps [id] from this Portal: the tile takes no tap and doesn't say how it stands. */
    fun hidden(id: String, last: HaClient.EntityState?, r: HaDashboardGuard.Rules): Boolean =
        HaDashboardGuard.keptAway(detail(id, last), r)

    const val LOOK_MS = 3_000L
    private const val SAY_MS = 300L

    private fun isGroup(id: String) = id.startsWith("group.")

    /** Its id alone doesn't tell a door, the water or the car, nor whether others are inside. */
    private fun mayHide(id: String) = HaTileTruth.isCover(id) || CcPolicy.plain(id)

    /** Nothing about these is known until they are read. */
    private fun readsFirst(id: String) = HaTileTruth.isScene(id) || isGroup(id) || CcPolicy.plain(id) || id.startsWith("script.")

    private fun moving(d: HaDashboardApi.Detail) = HaTileTruth.isCover(d.entityId) && d.state in MOVING

    private fun house(details: List<HaDashboardApi.Detail>) =
        HaDashboardApi.House(listOf(HaDashboardApi.Area("", "", details.map { it.entityId }, details)), emptyList())

    private fun detail(id: String, last: HaClient.EntityState?) =
        detail(id, last?.friendlyName ?: id, last?.rawState.orEmpty(), last?.deviceClass)

    private fun detail(e: CcEntity) = detail(e.id, e.name, e.state, e.deviceClass)

    private fun detail(id: String, name: String, state: String, cls: String?) = HaDashboardApi.Detail(entityId = id,
        domain = id.substringBefore('.', ""), friendlyName = name, state = state, brightnessPct = null, currentTemp = null,
        targetTemp = null, hvacAction = null, mediaTitle = null, mediaArtist = null, unit = "", deviceClass = cls)
  }
}
