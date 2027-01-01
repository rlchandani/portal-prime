/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.json.JSONObject

/**
 * Kids mode, as far as it reaches beyond Home Control's own pages. It is left with the kids PIN at this Portal or from a
 * paired phone, which is the grown-ups' and also their way back when no PIN was set. Household sync never touches the mode.
 */
internal object KidsLock {
  /** Only how the map looks: a child may turn it. */
  private val HARMLESS = setOf("planStyle", "darkTheme", "reducedMotion")

  const val WITH_PIN = "Kids mode is on. To change this, leave it in Home Control with the kids PIN, or use a paired phone."
  const val NO_PIN = "Kids mode is on and no kids PIN is set. A grown-up can change this from a paired phone."
  const val PIN_FIRST = "Set a kids PIN first, in Home Control › Settings › Kids & guests."

  /** Why whoever stands at this Portal may not write [body] to Home Control's settings; null when they may. */
  fun refusal(s: ControlCenterConfig.Settings, hasPin: Boolean, body: JSONObject): String? = when {
    s.kids && body.length() > 0 && body.keys().asSequence().all { it in HARMLESS } -> null
    s.kids -> if (hasPin) WITH_PIN else NO_PIN
    // Without a PIN nobody at the Portal could leave it again.
    body.opt("portalMode") == ControlCenterConfig.MODE_KIDS && !hasPin -> PIN_FIRST
    else -> null
  }
}
