/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** Keep a small set of local controls; audio, camera and network owners are transient. */
internal object ToolsPaneRetention {
    // Reminders is a local control too: once composed it stays (a rail switch used to drop it).
    private val local = setOf("alarm", "timers", "reminders", "countdowns", "converter", "lamp")
    // Every local pane fits: a hidden pane is inactive (lifecycle CREATED, no producers), so keeping
    // all six costs a little memory and saves a full first composition on each return.
    private const val CAPACITY = 6
    /**
     * Composed hidden under the library ahead of their first open, one per idle moment, in this order
     * (a first open composed its pane inside the tap: Reminders measured 145 ms on Family). Each stays
     * inactive (lifecycle CREATED) until opened, so its first open only flips which layer draws.
     */
    val PREBUILT_WORKSPACES = listOf("reminders", "alarm", "timers", "countdowns", "converter", "lamp")
    /** After a transient tool closes, how long its hidden workspace waits (past idle) before it is swapped
     *  back to the last local tool: off the close frame, and well before anyone could reopen a tool. */
    const val TRANSIENT_RELEASE_MS = 250L
    /** Gap between two prebuilt panes, so no idle frame composes more than one. */
    const val PREBUILD_GAP_MS = 400L
    /** After the Tools tab itself was composed ahead, so the two never share an idle frame. */
    const val PREBUILD_DELAY_MS = 1_000L

    /** Local tools (and Reminders) whose open workspace may stay composed, hidden, under the library. */
    fun keepsWorkspace(id: String): Boolean = id in local

    fun afterSelection(previous: List<String>, selected: String): List<String> {
        val retained = previous.filter { it in local && it != selected }.distinct()
        return if (selected in local) (retained + selected).takeLast(CAPACITY)
        else retained.takeLast(CAPACITY) + selected
    }
}
