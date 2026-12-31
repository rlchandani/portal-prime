/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

/**
 * The screen's own state on top of [HaDashboardState]: the chosen room, optimistic tile states
 * (held until a fetch after the call lands, reverted the moment HA refuses), the toast, the
 * last-fired scene and sparkline history. Immutable; every change returns a copy. Unit-tested
 * ([HaDashboardSessionTest]).
 */
data class HaDashboardSession(
    val roomId: String? = null,
    val overrides: Map<String, HaDashboardApi.Detail> = emptyMap(),
    val pending: Set<String> = emptySet(),
    /** The tiles with the red ring: what the toast says didn't happen. */
    val failedIds: Set<String> = emptySet(),
    val toast: Toast? = null,
    val firedScene: String? = null,
    val history: Map<String, List<Float>> = emptyMap(),
    /** Overrides whose call got no reply: true or not, only the next read can tell. */
    val unsure: Set<String> = emptySet(),
    /** The room whose "Show more" was tapped; kept here so that turning the Portal doesn't close it. */
    val openRoom: String? = null,
) {
  /** A message pill; [retry] adds "Try again". [serial] makes two equal messages distinct. */
  data class Toast(val text: String, val icon: String, val retry: Action? = null, val serial: Long = 0)

  /** Something the user asked HA to do (kept so "Try again" can repeat it). */
  sealed interface Action {
    val label: String
    /** [yes]: what to remember once it was confirmed ([CcUnclear.yes]); so in [Scene]. */
    data class Tap(val detail: HaDashboardApi.Detail, val yes: String? = null) : Action { override val label get() = detail.friendlyName }
    data class Dim(val detail: HaDashboardApi.Detail, val pct: Int) : Action { override val label get() = detail.friendlyName }
    data class Temp(val detail: HaDashboardApi.Detail, val target: Float) : Action { override val label get() = detail.friendlyName }
    /** [before]: on "Try again", how many of the room's devices the earlier tries already dealt with. */
    data class AllOff(val roomName: String, val details: List<HaDashboardApi.Detail>, val before: Int = 0) : Action {
      override val label get() = roomName
    }
    data class Scene(val id: String, val name: String, val members: List<String>? = null, val yes: String? = null) : Action { override val label get() = name }
  }

  /** The chosen room, or the first one when nothing (or a vanished room) is chosen. */
  fun room(house: HaDashboardApi.House): HaDashboardApi.Area? =
      house.areas.firstOrNull { it.id == roomId } ?: house.areas.firstOrNull()

  /** [details] with this session's optimistic states laid over them. */
  fun effective(details: List<HaDashboardApi.Detail>): List<HaDashboardApi.Detail> =
      if (overrides.isEmpty()) details else details.map { overrides[it.entityId] ?: it }

  /** Another room starts with "Show more" closed, and so does this one when it is chosen again later. */
  fun select(id: String): HaDashboardSession =
      copy(roomId = id, failedIds = emptySet(), openRoom = openRoom.takeIf { it == id })

  /** "Show more" was tapped in room [id]. */
  fun showAll(id: String): HaDashboardSession = copy(openRoom = id)

  /** The tiles [action] changes, as they should look straight away. */
  fun begin(action: Action): HaDashboardSession {
    val shown = optimistic(action)
    return copy(overrides = overrides + shown.associateBy { it.entityId },
        pending = pending + shown.map { it.entityId }, failedIds = emptySet(), unsure = unsure - shown.map { it.entityId }.toSet(),
        firedScene = (action as? Action.Scene)?.id ?: firedScene)
  }

  /** HA accepted [action]: keep showing it until the next fetch confirms. */
  fun succeeded(action: Action, serial: Long): HaDashboardSession {
    val ids = optimistic(action).map { it.entityId }.toSet()
    val next = copy(pending = pending - ids)
    return when (action) {
      is Action.Scene -> next.copy(toast = Toast("${action.name} scene on", "check", serial = serial))
      is Action.AllOff -> next.copy(toast = Toast(offText(action), "power", serial = serial))
      else -> next
    }
  }

  /** After a "Try again" only what it did is claimed: an earlier device may never have answered. */
  private fun offText(action: Action.AllOff): String = when {
    action.before == 0 -> "Everything in ${action.roomName} is off"
    action.details.size == 1 -> "1 more in ${action.roomName} is off"
    else -> "${action.details.size} more in ${action.roomName} are off"
  }

  /**
   * What became of [action]: one reply per device for "All off", in the order of its details, else a single one.
   * [once]: it was sent so that a refusal can be told from a lost reply ([HaDashboardGuard.once]).
   */
  internal fun answered(action: Action, replies: List<HaReply>, serial: Long, once: Boolean): HaDashboardSession = when {
    replies.all { it == HaReply.DONE } -> succeeded(action, serial)
    replies.all { it == HaReply.LOST } -> unanswered(action, serial)
    action is Action.AllOff && (action.before > 0 || replies.any { it != HaReply.REFUSED }) -> partlyOff(action, replies, serial)
    else -> failed(action, serial, refused = once)
  }

  /**
   * Some of "All off" didn't work: those that did stay off, those that didn't go back with a red ring and are all that
   * "Try again" sends. One without a reply keeps its place until the next read and is never sent again ([unanswered]).
   */
  private fun partlyOff(action: Action.AllOff, replies: List<HaReply>, serial: Long): HaDashboardSession {
    fun those(reply: HaReply) = action.details.zip(replies).filter { it.second == reply }.map { it.first }
    val failed = those(HaReply.REFUSED)
    val lost = those(HaReply.LOST)
    val failedIds = failed.map { it.entityId }.toSet()
    val total = action.before + action.details.size
    val text = when {
      failed.isEmpty() -> "No answer from ${lost.size} of $total · check ${action.roomName}"
      lost.isEmpty() -> "${failed.size} of $total didn't switch off"
      else -> "${failed.size} of $total didn't switch off · no answer from ${lost.size}"
    }
    return copy(overrides = overrides - failedIds, pending = pending - action.details.map { it.entityId }.toSet(),
        unsure = unsure + lost.map { it.entityId }, failedIds = failedIds,
        toast = Toast(text, "alert", if (failed.isEmpty()) null else action.copy(details = failed, before = total - failed.size), serial))
  }

  /**
   * [action] didn't happen: revert at once, ring its tiles red and offer "Try again". [refused]: Home Assistant did
   * answer, and said no.
   */
  fun failed(action: Action, serial: Long, refused: Boolean = false): HaDashboardSession {
    val ids = optimistic(action).map { it.entityId }.toSet()
    return copy(overrides = overrides - ids, pending = pending - ids,
        failedIds = ids, firedScene = if (action is Action.Scene) null else firedScene,
        toast = Toast("Couldn't change ${action.label} · Home Assistant ${if (refused) "refused" else "didn't answer"}",
            "alert", action, serial))
  }

  /**
   * No reply to [action]: it may well have been carried out, so the tile doesn't jump back, nothing offers to send it
   * again, and the household is told to look. The next read decides.
   */
  fun unanswered(action: Action, serial: Long): HaDashboardSession {
    val ids = optimistic(action).map { it.entityId }.toSet()
    return copy(pending = pending - ids, unsure = unsure + ids,
        toast = Toast("No answer · check ${action.label}", "alert", serial = serial))
  }

  /** The next read failed too: back to what was last known instead of a guess. */
  fun unread(): HaDashboardSession = copy(overrides = overrides - unsure, unsure = emptySet())

  /** Offline: nothing is sent; say why. */
  fun refusedOffline(action: Action, serial: Long): HaDashboardSession {
    val text = when (action) {
      is Action.Scene -> "Offline · scenes run when Home Assistant is back"
      is Action.Temp -> "Offline · thermostat paused"
      is Action.Dim -> "Offline · dimmer paused"
      else -> "Offline · can't change ${action.label} right now"
    }
    return copy(toast = Toast(text, "wifioff", serial = serial))
  }

  /** A fresh fetch landed: drop the optimistic states it now answers for (not ones still in flight). */
  fun fetched(): HaDashboardSession = copy(overrides = overrides.filterKeys { it in pending }, unsure = emptySet())

  fun dismissToast(serial: Long): HaDashboardSession =
      if (toast?.serial == serial) copy(toast = null, failedIds = emptySet()) else this

  fun withHistory(id: String, values: List<Float>): HaDashboardSession = copy(history = history + (id to values))

  companion object {
    /** The tiles an action changes, in their expected new state (scenes change nothing we can predict). */
    fun optimistic(action: Action): List<HaDashboardApi.Detail> = when (action) {
      is Action.Tap -> listOf(HaEntityLook.tapped(action.detail))
      is Action.Dim -> listOf(HaEntityLook.dimmed(action.detail, action.pct))
      is Action.Temp -> listOf(action.detail.copy(targetTemp = action.target))
      is Action.AllOff -> action.details.map { it.copy(state = "off") }
      is Action.Scene -> emptyList()
    }
  }
}
