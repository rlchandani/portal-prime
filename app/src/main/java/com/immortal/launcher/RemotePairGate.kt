/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Who may try a pairing PIN. Found 2026-12-05: with a then-global `Access-Control-Allow-Origin: *` and a body read whatever its
 * type, any web page a household member opened could post `text/plain` guesses to the Portal without a CORS
 * preflight, burning the PIN and rate-limiting the owner's phone. Now the body must be JSON (a browser preflights
 * that) and a browser's Origin must be a Portal on the home network; native clients send no Origin. Pure.
 */
internal object RemotePairGate {
  fun allowed(contentType: String?, origin: String?): Boolean {
    if (contentType?.trim()?.lowercase()?.startsWith("application/json") != true) return false
    return origin.isNullOrBlank() || RemoteRoster.isHouseholdBase(origin.trim())
  }
}
