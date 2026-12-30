/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import com.immortal.launcher.HaDashboardGuard.Verdict
import com.immortal.launcher.HaDashboardSession.Action

/**
 * Taps on Home's Home Assistant card. A garage, gate or house door and the water ask first, by the rules and in the
 * words of the Home Assistant page ([HaDashboardGuard], [HaDashboardGate]); everything else goes at once. Main thread
 * only. [onTap] is [HaTileRunner.tap], [onRefuse] is [HaTileRunner.refuse].
 */
internal class HaCardTaps(
    private val truth: () -> HaTileTruth,
    private val rules: () -> HaDashboardGuard.Rules,
    now: () -> Long,
    private val onTap: (id: String, to: HaAim?) -> Unit,
    private val onRefuse: (id: String, kids: Boolean) -> Unit,
) {
  /** The tile the open question, or the last tap, is about. */
  private var tapped = ""
  private val gate = HaDashboardGate(decide = { decide(it as Action.Tap, truth(), rules()) }, now = now,
      send = { action, asked -> send(action as Action.Tap, asked) }, refuse = { onRefuse(tapped, it == HaDashboardGuard.KIDS) })

  val question: HaDashboardGuard.Question? get() = gate.question

  fun tap(id: String) {
    val action = Action.Tap(detail(id, truth().last(id)))
    // The first yes is still on its way: asking again now could only send it twice.
    if (truth().busy(id) && decide(action, truth(), rules()) is Verdict.Ask) return
    tapped = id
    gate.request(action)
  }

  fun shown(q: HaDashboardGuard.Question) = gate.shown(q)
  fun confirm(q: HaDashboardGuard.Question) = gate.confirm(q)
  fun cancel() = gate.cancel()
  fun dismiss() = gate.dismiss()
  fun recheck() = gate.recheck()

  private fun send(action: Action.Tap, asked: Boolean) {
    val d = action.detail
    // A door goes the way the tile or the question said, or stops. Everything else is turned round.
    val door = HaTileTruth.isCover(d.entityId) && HaDashboardGuard.guarded(d, rules().car)
    onTap(d.entityId, when {
      door && moving(d) -> HaAim.STOP
      !door && !asked -> null
      HaEntityLook.tapService(d).service in STARTS -> HaAim.ON
      else -> HaAim.OFF
    })
  }

  companion object {
    private val MOVING = setOf("opening", "closing")
    private val STARTS = setOf("open_cover", "turn_on")

    /** Kids mode keeps [id] from this Portal: the tile takes no tap and doesn't say how it stands. */
    fun hidden(id: String, last: HaClient.EntityState?, r: HaDashboardGuard.Rules): Boolean =
        HaDashboardGuard.keptAway(detail(id, last), r)

    private fun moving(d: HaDashboardApi.Detail) = HaTileTruth.isCover(d.entityId) && d.state in MOVING

    fun decide(action: Action.Tap, truth: HaTileTruth, r: HaDashboardGuard.Rules): Verdict {
      val id = action.detail.entityId
      val last = truth.last(id)
      val now = detail(id, last)
      if (HaDashboardGuard.keptAway(now, r)) return Verdict.Refuse(HaDashboardGuard.KIDS)
      // The tile itself refuses a lock.
      if (HaTileTruth.isLock(id)) return Verdict.Send(action)
      // Without an answer nobody can tell a blind from the front door.
      if (last == null && HaTileTruth.isCover(id)) return Verdict.Refuse("")
      // Stopping a door never asks.
      if (!HaDashboardGuard.guarded(now, r.car) || moving(now)) return Verdict.Send(action)
      val house = HaDashboardApi.House(listOf(HaDashboardApi.Area("", "", listOf(id), listOf(now))), emptyList())
      return HaDashboardGuard.decide(action, house, r)
    }

    private fun detail(id: String, last: HaClient.EntityState?) = HaDashboardApi.Detail(entityId = id,
        domain = id.substringBefore('.', ""), friendlyName = last?.friendlyName ?: id, state = last?.rawState.orEmpty(),
        brightnessPct = null, currentTemp = null, targetTemp = null, hvacAction = null, mediaTitle = null, mediaArtist = null,
        unit = "", deviceClass = last?.deviceClass)
  }
}
