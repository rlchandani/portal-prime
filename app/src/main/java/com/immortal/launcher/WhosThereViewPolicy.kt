/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Which Home to show, and what stays private. The mock's rules:
 * 1 person → their Home · 2+ recognised → Family view · anyone else near → private blurs ·
 * unsure → shared (or "Is this you?" when they're alone) · unknown → shared.
 */
internal sealed interface WhosThereView {
  data object Shared : WhosThereView

  /**
   * One person's Home. [othersNear] blurs their private items; [confirm] is the medium-confidence
   * "Is this you?" state (non-private cards show, private stays blurred until they tap Yes).
   * [picked] = chosen by tapping a name in "Not you?", not by a face match: their Home shows, but private items
   * stay hidden and can't be revealed until the camera actually recognises them (a tap is not a face match —
   * found 2026-12-04: anyone could pick an adult and tap Show).
   */
  data class Personal(val personId: String, val othersNear: Boolean, val confirm: Boolean = false,
      val picked: Boolean = false) : WhosThereView

  /** Two or more recognised people: things they may all see, private for nobody. */
  data class Family(val personIds: List<String>) : WhosThereView
}

internal object WhosThereViewPolicy {
  /** The personal view returns to shared this long after the last presence beat (mock: 45 s). */
  const val LEAVE_AFTER_MS = 45_000L
  /** "Show" on a blurred card reveals it for this long. */
  const val REVEAL_MS = 30_000L
  /** After "Not you?" → shared, ignore re-recognition of the same person for a while. */
  const val NOT_YOU_HOLD_MS = 120_000L

  fun select(outcome: GlanceOutcome, people: List<WhosTherePerson>, nowMs: Long): WhosThereView {
    val active = people.filter { it.recognisableAt(nowMs) }.associateBy { it.id }
    val recognised = outcome.recognised.filter { it in active }
    return when {
      // Sorted, so the same people are the same view however the look listed them.
      recognised.size >= 2 -> WhosThereView.Family(recognised.sorted())
      recognised.size == 1 -> WhosThereView.Personal(recognised.single(), othersNear = outcome.faceCount > 1)
      outcome.unsure != null && outcome.unsure in active && outcome.faceCount == 1 ->
        WhosThereView.Personal(outcome.unsure, othersNear = false, confirm = true)
      else -> WhosThereView.Shared
    }
  }

  /**
   * A later glance while someone's Home is up. A second face blurs private items but never
   * swaps the Home out from under its owner; a second recognised adult merges to Family.
   */
  fun update(current: WhosThereView, outcome: GlanceOutcome, people: List<WhosTherePerson>, nowMs: Long): WhosThereView {
    val fresh = select(outcome, people, nowMs)
    if (current !is WhosThereView.Personal || outcome.nobody) return fresh
    val ownerStillHere = current.personId in outcome.recognised
    return when {
      fresh is WhosThereView.Family && ownerStillHere -> fresh
      ownerStillHere -> current.copy(othersNear = outcome.faceCount > 1, confirm = false, picked = false)
      // Several faces and none clearly the owner (turned away, poor light): keep their Home but
      // private. A single unknown face means the owner left, so the shared Home returns.
      fresh == WhosThereView.Shared && outcome.faceCount >= 2 && !current.confirm -> current.copy(othersNear = true)
      else -> fresh
    }
  }

  /**
   * [update] for a look that still runs: it greets, but it may have seen one face of several. So others count as near
   * until the finished look says they are alone, or a private item would show until the second face is seen. Only whom
   * an earlier finished look found alone stays so.
   */
  fun early(current: WhosThereView, outcome: GlanceOutcome, people: List<WhosTherePerson>, nowMs: Long): WhosThereView {
    val next = update(current, outcome, people, nowMs)
    if (next !is WhosThereView.Personal) return next
    val foundAlone = current is WhosThereView.Personal && current.personId == next.personId && !current.othersNear && !current.confirm
    return next.copy(othersNear = next.othersNear || !foundAlone)
  }

  /**
   * The view after a look has ended. Cut short ([finished] false: Home was left, a call came, the camera failed) it may
   * have missed the others just like one that still runs.
   */
  fun after(current: WhosThereView, outcome: GlanceOutcome, people: List<WhosTherePerson>, nowMs: Long, finished: Boolean): WhosThereView =
      if (finished) update(current, outcome, people, nowMs) else early(current, outcome, people, nowMs)

  /** Somebody's private items are covered only because their look was cut short: look once more. */
  fun looksAgain(view: WhosThereView, outcome: GlanceOutcome, finished: Boolean): Boolean =
      !finished && view is WhosThereView.Personal && view.othersNear && outcome.faceCount <= 1

  /**
   * The view that may be on screen now. Recognition off, paused for everyone, or Guest mode on: the shared Home, for
   * whoever is standing there. A person deleted, paused or opted out while their Home is up drops out of it.
   */
  fun permitted(view: WhosThereView, people: List<WhosTherePerson>, enabled: Boolean, pausedUntilMs: Long,
      guests: Boolean, nowMs: Long): WhosThereView {
    if (!enabled || guests || pausedUntilMs > nowMs) return WhosThereView.Shared
    fun ok(id: String) = people.firstOrNull { it.id == id }?.recognisableAt(nowMs) == true
    return when (view) {
      is WhosThereView.Personal -> if (ok(view.personId)) view else WhosThereView.Shared
      is WhosThereView.Family -> view.personIds.filter(::ok).let {
        when (it.size) { 0 -> WhosThereView.Shared; 1 -> WhosThereView.Personal(it[0], othersNear = true); else -> WhosThereView.Family(it) }
      }
      WhosThereView.Shared -> view
    }
  }

  /** Whose Home an operator check shows: the test person first, so a one-person view is never a real person's. */
  fun simulated(enrolled: List<String>): List<String> = enrolled.sortedByDescending { it == WhosThereDebug.TEST_ID }

  /** People whose Home the view is for (for the indicator and tint). */
  fun people(view: WhosThereView): List<String> = when (view) {
    WhosThereView.Shared -> emptyList()
    is WhosThereView.Personal -> listOf(view.personId)
    is WhosThereView.Family -> view.personIds
  }
}

/** The private-items rule, separate from layout so it is testable on its own. */
internal object WhosTherePrivacy {

  data class Context(
      val view: WhosThereView,
      val owner: WhosTherePerson?,
      val inCall: Boolean,
      val hidePrivateWhenOthersNear: Boolean,
      /** The last "Show", or null; it counts only for the person who tapped it. */
      val reveal: Reveal?,
      val nowMs: Long,
      /** Kids mode is on for this Portal: a grown-up's private items are not for whoever uses it, "Show" or not. */
      val kids: Boolean,
  )

  /** [personId]'s Home may show their private items until [untilMs]. Never anybody else's. */
  data class Reveal(val personId: String, val untilMs: Long)

  /** True when the personal view's private items (reminders, private events) must be hidden. */
  fun hidePrivate(c: Context): Boolean {
    val view = c.view
    if (c.kids) return true
    if (view !is WhosThereView.Personal) return true // shared and family views never show private items
    if (c.owner == null || c.owner.role.parentManaged) return true // kids have no private items
    if (view.confirm || view.picked) return true
    if (c.reveal != null && c.reveal.personId == view.personId && c.reveal.untilMs > c.nowMs) return false // the owner tapped Show
    // A call owns the camera, so we can't see who walked in: stay private.
    if (c.inCall) return true
    return view.othersNear && c.hidePrivateWhenOthersNear
  }

  /** Only the Home's owner (alone or with others near) may reveal; never in Family view or Kids mode. */
  fun canReveal(c: Context): Boolean {
    val view = c.view
    return !c.kids && view is WhosThereView.Personal && !view.confirm && !view.picked && c.owner != null &&
        !c.owner.role.parentManaged
  }
}
