/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.ZoneId

/** One accepted request, from its countdown to its end. Compared by identity. */
internal class RoomLookTicket

internal sealed interface RoomLookStart {
  data class Go(val ticket: RoomLookTicket) : RoomLookStart
  data class Refused(val why: RoomLookRefusal) : RoomLookStart
}

/**
 * The one place that says yes. Holds the permission in memory only, so an app or Portal restart ends it and no stored
 * file, backup or sync can bring it back; and lets one request run at a time. Extra requests are dropped, never queued.
 * Safe from any thread.
 */
internal class RoomLookGate(private val store: RoomLookRepository) {
  private var grant: RoomLookGrant? = null
  private var running: RoomLookTicket? = null

  /** Pairs this Portal with one Home Assistant user. Null when done. Ends any permission: a new pairing starts off. */
  @Synchronized
  fun pair(pairing: RoomLookPairing, person: RoomLookPerson): RoomLookRefusal? {
    if (!person.present) return RoomLookRefusal.NEEDS_PERSON
    grant = null
    return if (store.update { it.copy(pairing = pairing) }) null else RoomLookRefusal.NOT_STORED
  }

  /** "Forget Home Assistant". Never needs a person. The day's requests stay counted. False: it couldn't be erased. */
  @Synchronized
  fun forget(): Boolean {
    grant = null
    return store.update { it.copy(pairing = null) }
  }

  /** Allows pictures for [time]. Null when allowed. Asking again starts a new period. */
  @Synchronized
  fun allow(time: RoomLookTime, now: RoomLookMoment, person: RoomLookPerson, facts: RoomLookFacts): RoomLookRefusal? {
    if (!person.present) return RoomLookRefusal.NEEDS_PERSON
    val pairing = store.state.pairing ?: return RoomLookRefusal.NOT_PAIRED
    if (pairing.haMark != facts.haMark) return ended(RoomLookRefusal.HA_CHANGED, facts)
    val quiet = facts.quiet ?: return RoomLookRefusal.QUIET_HOURS
    val next = RoomLookWindow.grant(time, now, quiet, facts.zone)
    RoomLookWindow.over(next, now, quiet, facts.zone)?.let { return it }
    grant = next
    return null
  }

  /** Off, by anyone. A running request then fails its next [check]. */
  @Synchronized
  fun stop() { grant = null }

  /** The end of the permission for "Pictures allowed until 6:00 PM", or null when off. Ends one that is over. */
  @Synchronized
  fun allowedUntil(now: RoomLookMoment, quiet: RoomLookQuiet?, zone: ZoneId): Long? {
    val g = grant ?: return null
    if (quiet != null && RoomLookWindow.over(g, now, quiet, zone) == null) return RoomLookWindow.endsAt(g, quiet, zone)
    grant = null
    return null
  }

  /** A request arrived. [RoomLookStart.Go] has counted it against the limits; end it with [finished]. */
  @Synchronized
  fun begin(now: RoomLookMoment, facts: RoomLookFacts): RoomLookStart {
    val asked = store.state.asked
    val why = check(now, facts) ?: RoomLookRefusal.ALREADY_RUNNING.takeIf { running != null } ?: RoomLookLimits.refusal(asked, now)
    if (why != null) return RoomLookStart.Refused(why)
    // Not counted means not taken: a store that can't be written must not lift the limits.
    if (!store.update { it.copy(asked = RoomLookLimits.record(it.asked, now)) }) return RoomLookStart.Refused(RoomLookRefusal.NOT_STORED)
    return RoomLookStart.Go(RoomLookTicket().also { running = it })
  }

  /** May a running request still go on? Ask during the countdown and again right before the picture is sent. */
  @Synchronized
  fun check(now: RoomLookMoment, facts: RoomLookFacts): RoomLookRefusal? =
      RoomLookPolicy.refusal(store.state.pairing, grant, now, facts)?.let { ended(it, facts) }

  /** The request is over, however it went. A late call for an older request does nothing. */
  @Synchronized
  fun finished(ticket: RoomLookTicket) {
    if (running === ticket) running = null
  }

  private fun ended(why: RoomLookRefusal, facts: RoomLookFacts): RoomLookRefusal {
    if (why in RoomLookPolicy.ENDS_PERMISSION) grant = null
    // Another Home Assistant (or token) is saved now: this pairing is void, even if the old one comes back later.
    // With none saved the pairing stays, but refuses until the same connection is back.
    if (why == RoomLookRefusal.HA_CHANGED && facts.haMark != null) store.update { it.copy(pairing = null) }
    return why
  }
}
