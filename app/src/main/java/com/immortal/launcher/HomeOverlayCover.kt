/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * The surface-agnostic generalization of [HomeMusicCover]: an owned full-screen screen can be an in-window
 * LAYER drawn over a zero-alpha (hidden-but-alive) Home, so returning to Home is an alpha flip — no surface
 * teardown, no full re-render. Home keeps its recorded display list while hidden, so showing it again
 * recomposes nothing and re-records nothing (the principle [HomeMusicCover] documents).
 *
 * One graphicsLayer alpha drives Home, computed from whether ANY full-cover overlay is currently on top.
 * [HomeOverlayKind.MUSIC] keeps its exact, carefully-tuned choreography in [HomeMusicCover] (the reference,
 * never regressed here): this object only folds Music's "is Home hidden" result into the single Home alpha
 * alongside [HomeOverlayKind.CONTROL_CENTER]. New kinds add a close plan and an open/close path of their own.
 * Pure.
 */
internal enum class HomeOverlayKind { MUSIC, CONTROL_CENTER }

/** One frame's step of leaving a non-Music overlay (see [HomeOverlayCover.closePlan]). */
internal enum class OverlayCloseStep { UNCOVER_HOME, SETTLE, SHOW_HOME, REMOVE_OVERLAY }

internal object HomeOverlayCover {
    /**
     * The single alpha for Home's layers. Hidden (0) while Music hides it ([musicHidesHome], computed by
     * [HomeMusicCover.homeAlpha] so Music's behaviour is unchanged) OR while a full-cover overlay such as
     * Control Center is shown and Home has not yet been revealed for the closing alpha-flip frame.
     */
    fun homeAlpha(musicHidesHome: Boolean, overlayShown: Boolean, homeRevealed: Boolean): Float =
        if (musicHidesHome || (overlayShown && !homeRevealed)) 0f else 1f

    /**
     * The overlay that is the active full cover, newest wins (Control Center opened over a playing Music card
     * covers it). Read for diagnostics and Jarvis screen context; null when Home itself is in front.
     */
    fun active(controlCenterShown: Boolean, musicFull: Boolean): HomeOverlayKind? = when {
        controlCenterShown -> HomeOverlayKind.CONTROL_CENTER
        musicFull -> HomeOverlayKind.MUSIC
        else -> null
    }

    /**
     * Leaving a non-Music overlay, one step per frame. Home stays composed and warm beneath it, so this is the
     * tail of [HomeMusicCover.closePlan] without the home-reactivation steps: [OverlayCloseStep.SHOW_HOME]
     * swaps the two layers' alpha (no recomposition, no recording — the frame the household sees), then the
     * overlay's composition is torn down, already invisible, in [OverlayCloseStep.REMOVE_OVERLAY]. A
     * [OverlayCloseStep.SETTLE] frame (which draws nothing) sits between them so the overlay's disposal
     * (`onForgotten`/`applyChanges`) starts on a fresh vsync instead of piling onto the reveal frame.
     */
    fun closePlan(): List<OverlayCloseStep> =
        listOf(OverlayCloseStep.SHOW_HOME, OverlayCloseStep.SETTLE, OverlayCloseStep.REMOVE_OVERLAY)

    /** An overlay layer's own alpha: 0 for its last frame, once Home is shown, until it is removed. */
    fun overlayAlpha(homeRevealed: Boolean): Float = if (homeRevealed) 0f else 1f
}

/**
 * Process-level view of which in-window overlay is in front, read off Jarvis's binder thread (so it is
 * [Volatile]). Set only on the flag-ON path; stays false otherwise, so Jarvis screen context is unchanged
 * when [BuildConfig.PORTAL_INWINDOW_SURFACES] is off.
 */
internal object HomeOverlayState {
    @Volatile
    var controlCenterShown: Boolean = false
}
