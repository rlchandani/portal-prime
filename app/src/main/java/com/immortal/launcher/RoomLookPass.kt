/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** Who a picture is for: what the screen says, what is checked while it runs, and what its end means. */
internal interface RoomLookAsk {
  val title: String
  fun refusal(now: RoomLookMoment, facts: RoomLookFacts): RoomLookRefusal?
  /** The picture is for Home Assistant and isn't shown; [send] posts it. */
  val leaves: Boolean get() = false
  /** Posts [picture] and wipes it. Blocks; [moment] and [facts] are read anew for every check meanwhile. */
  fun send(picture: RoomLookPicture, moment: () -> RoomLookMoment, facts: () -> RoomLookFacts): RoomLookDelivery {
    picture.wipe()
    return RoomLookDelivery(RoomLookSent.NOT_ALLOWED)
  }
  /** The screen is done with it, however it went. May be called more than once. */
  fun finished()
}

/** Lets one tap start the picture screen; more taps do nothing until [over], or [RoomLookPass.VALID_MS]. Main thread. */
internal class RoomLookTap {
  private var sinceMs: Long? = null

  fun starts(nowMs: Long): Boolean {
    val since = sinceMs
    if (since != null && nowMs - since < RoomLookPass.VALID_MS) return false
    sinceMs = nowMs
    return true
  }

  fun over() { sinceMs = null }
}

/** "Try a picture here": nothing is asked of Home Assistant and the picture never leaves the Portal. */
internal object RoomLookTryHere : RoomLookAsk {
  override val title: String get() = RoomLookCopy.TRY_TITLE
  override fun refusal(now: RoomLookMoment, facts: RoomLookFacts) = RoomLookPolicy.testRefusal(now, facts)
  override fun finished() = Unit
}

/** A request [gate] said yes to. [post] is [RoomLookSender.send]. */
internal class RoomLookRequest(private val gate: RoomLookGate, private val ticket: RoomLookTicket,
                               private val post: (RoomLookTicket, RoomLookPicture, () -> Long) -> RoomLookDelivery) : RoomLookAsk {
  override val leaves: Boolean get() = true

  /** The camera is closed by now, so the wake word opens the microphone again: no reason to stop, as in [RoomLookSession.checked]. */
  override fun send(picture: RoomLookPicture, moment: () -> RoomLookMoment, facts: () -> RoomLookFacts): RoomLookDelivery =
      post(ticket, picture) { gate.leftMs(ticket, moment(), facts().copy(jarvisTalking = false)) }

  override val title: String get() = RoomLookCopy.HA_TITLE
  override fun refusal(now: RoomLookMoment, facts: RoomLookFacts) = gate.check(ticket, now, facts)
  override fun finished() = gate.finished(ticket)
}

/**
 * The only way into [RoomLookActivity]: one ask, taken once, in memory, within [VALID_MS]. Everything in this app runs
 * in one process, so "not exported" alone would let the fleet agent, the phone remote or a deep link open the screen by
 * its name. Without a pass it closes before it draws anything.
 *
 * A screen that never comes leaves its pass here, so [later] ends it after [VALID_MS]: the gate would otherwise wait for
 * that request until the next restart.
 */
internal class RoomLookPass(private val later: (delayMs: Long, task: () -> Unit) -> Unit) {
  private var ask: RoomLookAsk? = null
  private var untilMs = 0L
  /** Tells a timer whether its pass is still the one here; the same ask may come twice. */
  private var given = 0

  /** Right before starting the screen. An older one that was never used is over. */
  @Synchronized
  fun give(next: RoomLookAsk, nowMs: Long) {
    drop()
    ask = next
    untilMs = nowMs + VALID_MS
    val mine = ++given
    later(VALID_MS) { expire(mine) }
  }

  @Synchronized
  private fun expire(number: Int) {
    if (number == given) drop()
  }

  @Synchronized
  fun take(nowMs: Long): RoomLookAsk? {
    val taken = ask ?: return null
    ask = null
    if (nowMs <= untilMs) return taken
    taken.finished()
    return null
  }

  /** The screen couldn't be started. */
  @Synchronized
  fun drop() {
    ask?.finished()
    ask = null
  }

  companion object {
    const val VALID_MS = 5_000L
    val shared = RoomLookPass { delayMs, task -> CameraOwner.later(delayMs, task) }
  }
}
