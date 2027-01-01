/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** Bounded ownership of a Calls handoff's Meta ambient dismissal. Times are caller-supplied uptime. */
internal class PortalAmbientExitSession(
    private val windowMs: Long = 3_000L,
    private val maxAttempts: Int = 3,
) {
    private class Request(val ticket: Long, val untilMs: Long) {
        var attempts = 0
        var inFlight = false
    }

    private var pendingRequest: Request? = null

    val pending: Boolean
        @Synchronized get() = pendingRequest != null

    @Synchronized
    fun request(ticket: Long, nowMs: Long) {
        pendingRequest = Request(ticket, nowMs + windowMs)
    }

    /** Whether the request of this [ticket] may still act. */
    @Synchronized
    fun current(ticket: Long, nowMs: Long): Boolean =
        pendingRequest?.let { it.ticket == ticket && nowMs < it.untilMs } == true

    /**
     * Null (including a disappearing window's exception) leaves the click budget untouched. [tryDismiss] may wait for
     * another app for seconds, so it runs without the lock: the main thread must not wait here for it.
     */
    fun attempt(
        currentTicket: Long,
        portalHomeHandoff: Boolean,
        nowMs: Long,
        tryDismiss: () -> Boolean?,
    ): Boolean {
        val request = begin(currentTicket, portalHomeHandoff, nowMs) ?: return false
        val result = runCatching { tryDismiss() }.getOrNull()
        finish(request, result)
        return result == true
    }

    @Synchronized
    private fun begin(currentTicket: Long, portalHomeHandoff: Boolean, nowMs: Long): Request? {
        val request = pendingRequest ?: return null
        if (request.ticket != currentTicket || !portalHomeHandoff || nowMs >= request.untilMs) {
            pendingRequest = null
            return null
        }
        // A callback or another thread must not dismiss this same request twice.
        if (request.inFlight) return null
        request.inFlight = true
        return request
    }

    @Synchronized
    private fun finish(request: Request, result: Boolean?) {
        request.inFlight = false
        // A new request may have come meanwhile, even with the same ticket. Only finish our owner.
        if (pendingRequest === request) {
            when (result) {
                true -> pendingRequest = null
                false -> {
                    request.attempts++
                    if (request.attempts >= maxAttempts) pendingRequest = null
                }
                null -> Unit
            }
        }
    }
}
