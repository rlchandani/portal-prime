/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.time.ZoneId

/**
 * One accepted request, from its countdown to its end, bound to the permission it started under and to where its
 * picture goes. Compared by identity.
 */
internal class RoomLookTicket(internal val grant: RoomLookGrant, val target: RoomLookTarget)

internal sealed interface RoomLookStart {
  data class Go(val ticket: RoomLookTicket) : RoomLookStart
  data class Refused(val why: RoomLookRefusal) : RoomLookStart
}

/** How "Forget Home Assistant" went. */
internal enum class RoomLookForgotten(val code: String) {
  DONE("forgotten"),
  /** Everything is erased here, but a Home Assistant may go on showing the last picture (or whether one does couldn't be read). */
  CARD_FAILED("forgotten_card_failed"),
  /** The pairing is still stored and off; the owed cards stay scheduled. */
  NOT_ERASED("not_erased"),
  ALREADY_FORGETTING("already_forgetting"),
}

/**
 * The one place that says yes. Holds the permission in memory only, so an app or Portal restart ends it and no stored
 * file, backup or sync can bring it back; and lets one request run at a time. Extra requests are dropped, never queued.
 *
 * | State      | Event                                          | Next                                              |
 * |------------|------------------------------------------------|---------------------------------------------------|
 * | idle       | [allow], by a person, when paired              | allowed                                           |
 * | allowed    | [begin]                                        | running, with a ticket                            |
 * | allowed    | [stop], [pair], time, quiet hours, restart, HA | idle                                              |
 * | running    | [finished]                                     | allowed, or idle if the permission ended          |
 * | running    | the permission ends or is replaced             | its ticket never passes [check] again, also after |
 * |            |                                                | a new [allow]; [begin] waits for [finished]       |
 * | running    | the picture may have left                      | card owed as well, whatever follows               |
 * | card owed  | that target's card was SENT                    | no longer owed                                    |
 * | any        | [forget]                                       | forgetting: allow, begin, check and pair refuse   |
 * | forgetting | erased                                         | idle, not paired, nothing owed                    |
 * | forgetting | could not be erased                            | idle, still paired, cards still owed              |
 *
 * While [store] can't be read, everything but [stop] and [forget] refuses with UNREADABLE and nothing changes.
 *
 * "Card owed" belongs to a target and lives in [store], next to the other states. [store] must be the one the sender uses.
 *
 * Safe from any thread. [onEnded] runs when a permission ends, under this gate's lock: it must be quick
 * ([RoomLookSender.cancelPicture]).
 */
internal class RoomLookGate(private val store: RoomLookRepository, private val onEnded: () -> Unit = {}) {
  private var grant: RoomLookGrant? = null
  private var running: RoomLookTicket? = null
  private var forgetting = false

  /** Pairs this Portal with one Home Assistant user. Null when done. Ends any permission: a new pairing starts off. */
  @Synchronized
  fun pair(pairing: RoomLookPairing, person: RoomLookPerson): RoomLookRefusal? {
    if (forgetting) return RoomLookRefusal.FORGETTING
    if (!person.present) return RoomLookRefusal.NEEDS_PERSON
    if (!store.readable) return RoomLookRefusal.UNREADABLE
    end()
    return if (store.update { it.copy(pairing = pairing) }) null else RoomLookRefusal.NOT_STORED
  }

  /**
   * "Forget Home Assistant". Never needs a person; the day's requests stay counted. [lastCards]
   * ([RoomLookSender.lastCards]) gets the current target and one bounded try, then the addresses and secrets are
   * erased, whatever came of it. It waits for the network, so call this from a worker thread; the gate isn't locked
   * meanwhile, but refuses everything that could owe another card.
   */
  fun forget(lastCards: (current: RoomLookTarget?) -> Unit): RoomLookForgotten {
    val current = synchronized(this) {
      if (forgetting) return RoomLookForgotten.ALREADY_FORGETTING
      forgetting = true
      end()
      store.state.pairing?.target
    }
    try {
      // However it fails, the card is then still owed below, and that is what gets reported.
      runCatching { lastCards(current) }
      return erase()
    } finally {
      synchronized(this) { forgetting = false }
    }
  }

  @Synchronized
  private fun erase(): RoomLookForgotten {
    if (store.dropUnreadable()) return RoomLookForgotten.CARD_FAILED
    var owed = false
    val erased = store.update {
      owed = it.owedCards.isNotEmpty()
      it.copy(pairing = null, owedCards = emptyList())
    }
    return if (!erased) RoomLookForgotten.NOT_ERASED else if (owed) RoomLookForgotten.CARD_FAILED else RoomLookForgotten.DONE
  }

  /** Allows pictures for [time]. Null when allowed. Asking again starts a new period, which ends a running request. */
  @Synchronized
  fun allow(time: RoomLookTime, now: RoomLookMoment, person: RoomLookPerson, facts: RoomLookFacts): RoomLookRefusal? {
    if (forgetting) return RoomLookRefusal.FORGETTING
    if (!person.present) return RoomLookRefusal.NEEDS_PERSON
    if (!store.readable) return RoomLookRefusal.UNREADABLE
    val pairing = store.state.pairing ?: return RoomLookRefusal.NOT_PAIRED
    if (pairing.haMark != facts.haMark) return ended(RoomLookRefusal.HA_CHANGED, facts)
    val quiet = facts.quiet ?: return RoomLookRefusal.QUIET_HOURS
    val next = RoomLookWindow.grant(time, now, quiet, facts.zone)
    RoomLookWindow.over(next, now, quiet, facts.zone)?.let { return it }
    end() // a request under the old permission doesn't carry over
    grant = next
    return null
  }

  /** Off, by anyone. A running request then fails its next [check]. */
  @Synchronized
  fun stop() = end()

  /** The end of the permission for "Pictures allowed until 6:00 PM", or null when off. Ends one that is over. */
  @Synchronized
  fun allowedUntil(now: RoomLookMoment, quiet: RoomLookQuiet?, zone: ZoneId): Long? {
    val g = grant ?: return null
    if (quiet != null && RoomLookWindow.over(g, now, quiet, zone) == null) return RoomLookWindow.endsAt(g, quiet, zone)
    end()
    return null
  }

  /**
   * Is there still a permission? Ends one that is over, exactly as [begin] would, and also when the saved Home Assistant
   * changed. For [RoomLookListener], which must not listen a moment longer.
   */
  @Synchronized
  fun stillAllowed(now: RoomLookMoment, facts: RoomLookFacts): Boolean {
    refusal(now, facts)
    return grant != null && !forgetting
  }

  /**
   * What [begin] would answer, null for a yes. Counts and starts nothing. A permission that is over ends here as well, as in
   * [stillAllowed].
   */
  @Synchronized
  fun wouldRefuse(now: RoomLookMoment, facts: RoomLookFacts): RoomLookRefusal? {
    val asked = store.state.asked
    return refusal(now, facts) ?: RoomLookRefusal.ALREADY_RUNNING.takeIf { running != null } ?: RoomLookLimits.refusal(asked, now)
  }

  /** A request arrived. [RoomLookStart.Go] has counted it against the limits; end it with [finished]. */
  @Synchronized
  fun begin(now: RoomLookMoment, facts: RoomLookFacts): RoomLookStart {
    wouldRefuse(now, facts)?.let { return RoomLookStart.Refused(it) }
    // Not counted means not taken: a store that can't be written must not lift the limits.
    if (!store.update { it.copy(asked = RoomLookLimits.record(it.asked, now)) }) return RoomLookStart.Refused(RoomLookRefusal.NOT_STORED)
    // Both are there: [refusal] just said so, under this lock.
    val current = grant ?: return RoomLookStart.Refused(RoomLookRefusal.NOT_ALLOWED)
    val target = store.state.pairing?.target ?: return RoomLookStart.Refused(RoomLookRefusal.NOT_PAIRED)
    return RoomLookStart.Go(RoomLookTicket(current, target).also { running = it })
  }

  /**
   * May the request of [ticket] still go on? Ask during the countdown and before every post of its picture; nothing
   * else answers for a running request. Refuses unless it is the running one, under the very permission and pairing it
   * started with.
   */
  @Synchronized
  fun check(ticket: RoomLookTicket, now: RoomLookMoment, facts: RoomLookFacts): RoomLookRefusal? {
    if (running !== ticket) return if (forgetting) RoomLookRefusal.FORGETTING else RoomLookRefusal.NOT_RUNNING
    refusal(now, facts)?.let { return it }
    val same = grant === ticket.grant && store.state.pairing?.target == ticket.target
    return if (same) null else RoomLookRefusal.REPLACED
  }

  /**
   * How much longer the request of [ticket] may go on: 0 when [check] refuses, else the time to the end of its
   * permission, by whichever clock gets there first. For [RoomLookSender.send].
   */
  @Synchronized
  fun leftMs(ticket: RoomLookTicket, now: RoomLookMoment, facts: RoomLookFacts): Long {
    if (check(ticket, now, facts) != null) return 0L
    val quiet = facts.quiet ?: return 0L
    return minOf(ticket.grant.endElapsedMs - now.elapsedMs, RoomLookWindow.endsAt(ticket.grant, quiet, facts.zone) - now.wallMs)
  }

  private fun refusal(now: RoomLookMoment, facts: RoomLookFacts): RoomLookRefusal? =
      if (forgetting) RoomLookRefusal.FORGETTING
      else if (!store.readable) RoomLookRefusal.UNREADABLE
      else RoomLookPolicy.refusal(store.state.pairing, grant, now, facts)?.let { ended(it, facts) }

  /** The request is over, however it went. A late call for an older request does nothing. */
  @Synchronized
  fun finished(ticket: RoomLookTicket) {
    if (running === ticket) running = null
  }

  private fun end() {
    if (grant == null) return
    grant = null
    onEnded()
  }

  private fun ended(why: RoomLookRefusal, facts: RoomLookFacts): RoomLookRefusal {
    if (why in RoomLookPolicy.ENDS_PERMISSION) end()
    // Another Home Assistant (or token) is saved now: this pairing is void, even if the old one comes back later.
    // With none saved the pairing stays, but refuses until the same connection is back.
    if (why == RoomLookRefusal.HA_CHANGED && facts.haMark != null) store.update { it.copy(pairing = null) }
    return why
  }
}
