/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

/** Android considers dreaming interactive; retain an observed dream when seeding the screen. */
internal fun initialPresenceScreen(interactive: Boolean?, fallback: ScreenState): ScreenState =
    when (interactive) {
      true -> if (fallback == ScreenState.DREAMING) ScreenState.DREAMING else ScreenState.INTERACTIVE
      false -> ScreenState.OFF
      null -> fallback
    }

/**
 * The camera service said nobody is here, and neither it nor a touch has said otherwise since. Never true on a Portal
 * without that service, nor after a restart. It outlasts [PresenceState.confident]: the service may rest meanwhile.
 */
internal fun cameraSaysNobody(state: PresenceState): Boolean =
    state.presence == Presence.ABSENT && state.source == PresenceSource.PORTAL

/**
 * The dream or the screen changed and only hints at [presence]. That doesn't outweigh the camera's "nobody", but a hint
 * that somebody is here makes it unsure.
 */
internal fun presenceAfterGuess(previous: PresenceState, presence: Presence, screen: ScreenState, confident: Boolean): PresenceState =
    if (cameraSaysNobody(previous)) previous.copy(screen = screen, confident = confident && presence != Presence.PRESENT)
    else previous.copy(presence = presence, screen = screen, confident = confident, source = PresenceSource.PROXY)

/**
 * A dream began. Where the screen follows presence ([confident]) Android starts it because it saw someone; an always-on
 * frame also starts by itself in an empty room.
 */
internal fun presenceAfterDreamStarted(previous: PresenceState, confident: Boolean): PresenceState =
    if (confident) previous.copy(presence = Presence.PRESENT, screen = ScreenState.DREAMING, confident = true, source = PresenceSource.PROXY)
    else presenceAfterGuess(previous, Presence.PRESENT, ScreenState.DREAMING, confident = false)

/**
 * Whether the dream and sleep events can be trusted has changed: without that only the camera's "nobody" still counts.
 * One that has become unsure isn't made sure again by this.
 */
internal fun presenceAfterConfidence(previous: PresenceState, confident: Boolean): PresenceState =
    previous.copy(
        presence = if (confident || cameraSaysNobody(previous)) previous.presence else Presence.UNKNOWN,
        confident = confident && (previous.confident || !cameraSaysNobody(previous)),
    )

/** Somebody touched the screen though the camera says nobody is here. The touch is right; the screen stays as it is. */
internal fun presenceAfterTouch(previous: PresenceState, confident: Boolean): PresenceState =
    if (previous.presence == Presence.PRESENT) previous
    else previous.copy(presence = Presence.PRESENT, confident = confident, source = PresenceSource.PROXY)

/** The last touch is long ago ([TouchHold]) and the camera still says nobody: that counts again, but isn't sure. */
internal fun presenceAfterTouchHold(previous: PresenceState): PresenceState =
    if (previous.presence == Presence.ABSENT) previous.copy(source = PresenceSource.PORTAL)
    else previous.copy(presence = Presence.ABSENT, confident = false, source = PresenceSource.PORTAL)

/** Screen-on is not occupancy evidence; the runtime owner sets the transition timestamp. */
internal fun presenceAfterScreenOn(previous: PresenceState, confident: Boolean): PresenceState =
    presenceAfterConfidence(previous, confident).copy(
        screen = if (previous.screen == ScreenState.DREAMING) ScreenState.DREAMING else ScreenState.INTERACTIVE)

/**
 * An app window took input focus with the screen on, so no dream window is above it (Android 10
 * dreams are focus-taking windows, not activities). Opening an app over the frame without a tap
 * (fleet action, alert banner) fires no dream-stop, so this is the only signal that the dream is
 * gone from the screen. Occupancy is untouched: a remote open is not evidence that someone is here.
 */
internal fun presenceAfterAppFocused(previous: PresenceState): PresenceState =
    if (previous.screen == ScreenState.INTERACTIVE) previous else previous.copy(screen = ScreenState.INTERACTIVE)
