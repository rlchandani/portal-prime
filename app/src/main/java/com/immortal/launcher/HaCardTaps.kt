/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import com.immortal.launcher.HaDashboardGuard.Verdict
import com.immortal.launcher.HaDashboardSession.Action
import kotlinx.coroutines.Job

/**
 * Taps on Home's Home Assistant card. A garage, gate or house door, the water, and a scene or group that touches one ask
 * first, by the rules and in the words of the Home Assistant page ([HaDashboardGuard], [HaDashboardGate]); everything
 * else goes at once. Main thread only.
 */
internal class HaCardTaps(private val port: Port) {
  /** What the card gives and does. */
  interface Port {
    val truth: HaTileTruth
    fun rules(): HaDashboardGuard.Rules
    /** A clock that never jumps, in ms. */
    fun now(): Long
    /** [id] as Control Center has it; null when it doesn't. */
    fun known(id: String): CcEntity?
    /** Asks Home Assistant; what can't be read is left out. */
    suspend fun look(ids: List<String>): List<HaClient.EntityState>
    fun start(work: suspend () -> Unit): Job
    /** [HaTileRunner.tap] */
    fun tap(id: String, to: HaAim?)
    /** [HaTileRunner.refuse] */
    fun refuse(id: String, kids: Boolean)
    /** The household said yes to [scene]. */
    fun agreed(scene: Action.Scene)
  }

  /** The tile the open question, or the last tap, is about. */
  private var tapped = ""
  private var looking: Job? = null
  /** What was read for the last tap, for members that neither a tile nor Control Center knows. */
  private var found: Map<String, HaClient.EntityState> = emptyMap()
  private val gate = HaDashboardGate(decide = ::decide, now = port::now, send = ::send,
      refuse = { port.refuse(tapped, it == HaDashboardGuard.KIDS) })

  val question: HaDashboardGuard.Question? get() = gate.question

  fun tap(id: String) {
    if (looking?.isActive == true) return
    found = emptyMap()
    if (unread(id).isEmpty()) judge(id) else looking = port.start { lookUp(id); judge(id) }
  }

  private fun judge(id: String) {
    val action = action(id)
    // The first yes is still on its way: asking again now could only send it twice.
    if (port.truth.busy(id) && decide(action) is Verdict.Ask) return
    tapped = id
    gate.request(action)
  }

  fun shown(q: HaDashboardGuard.Question) = gate.shown(q)
  fun confirm(q: HaDashboardGuard.Question) = gate.confirm(q)
  fun cancel() = gate.cancel()
  fun recheck() = gate.recheck()

  /** The card went away: no answer is no, and a tap that is still being looked up is forgotten. */
  fun dismiss() {
    looking?.cancel()
    gate.dismiss()
  }

  private fun last(id: String): HaClient.EntityState? = port.truth.last(id) ?: found[id]

  private fun member(id: String): HaDashboardApi.Detail? = port.known(id)?.let { detail(it) } ?: last(id)?.let { detail(id, it) }

  /** What must be read before a tap on [id] can be judged: a scene or group itself, and the scene's covers nobody knows. */
  private fun unread(id: String): List<String> {
    if (!HaTileTruth.isScene(id) && !isGroup(id)) return emptyList()
    val self = last(id) ?: return listOf(id)
    // A group with a cover asks whatever kind it is.
    return if (isGroup(id)) emptyList() else self.members.orEmpty().filter { HaTileTruth.isCover(it) && member(it) == null }
  }

  /** At most two rounds, each id once: the tile, then its members. */
  private suspend fun lookUp(id: String) {
    var tried = emptySet<String>()
    while (true) {
      val ids = unread(id).filter { it !in tried }
      if (ids.isEmpty()) return
      tried = tried + ids
      found = found + port.look(ids).associateBy { it.entityId }
    }
  }

  private fun action(id: String): Action = last(id).let {
    if (HaTileTruth.isScene(id)) Action.Scene(id, it?.friendlyName ?: id, it?.members) else Action.Tap(detail(id, it))
  }

  private fun decide(action: Action): Verdict {
    val r = port.rules()
    return when (action) {
      is Action.Scene -> {
        val members = (last(action.id) ?: return Verdict.Refuse("")).members
        HaDashboardGuard.decide(action.copy(members = members), house(members.orEmpty().mapNotNull(::member)), r)
      }
      is Action.Tap -> when {
        isGroup(action.detail.entityId) -> {
          val members = (last(action.detail.entityId) ?: return Verdict.Refuse("")).members
          HaDashboardGuard.group(action, members, members.orEmpty().mapNotNull(::member).associateBy { it.entityId }, r)
        }
        action.detail.domain == "script" -> HaDashboardGuard.script(action, r)
        else -> device(action, r)
      }
      else -> Verdict.Refuse("") // the card has no other taps
    }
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

  private fun send(action: Action, asked: Boolean) = when (action) {
    is Action.Scene -> {
      if (asked) port.agreed(action)
      port.tap(action.id, null)
    }
    is Action.Tap -> port.tap(action.detail.entityId, aim(action.detail, asked))
    else -> Unit
  }

  /** A door goes the way the tile or the question said, or stops. What wasn't asked about is turned round. */
  private fun aim(d: HaDashboardApi.Detail, asked: Boolean): HaAim? {
    val door = HaTileTruth.moves(d.entityId) && HaDashboardGuard.guarded(d, port.rules().car)
    return when {
      door && moving(d) -> HaAim.STOP
      !door && !asked -> null
      d.domain == "script" -> HaAim.ON
      isGroup(d.entityId) -> when (d.state) { "on" -> HaAim.OFF; "off" -> HaAim.ON; else -> null }
      HaEntityLook.tapService(d).service in STARTS -> HaAim.ON
      else -> HaAim.OFF
    }
  }

  companion object {
    private val MOVING = setOf("opening", "closing")
    private val STARTS = setOf("open_cover", "open_valve", "turn_on")

    /** Kids mode keeps [id] from this Portal: the tile takes no tap and doesn't say how it stands. */
    fun hidden(id: String, last: HaClient.EntityState?, r: HaDashboardGuard.Rules): Boolean =
        HaDashboardGuard.keptAway(detail(id, last), r)

    private fun isGroup(id: String) = id.startsWith("group.")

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
