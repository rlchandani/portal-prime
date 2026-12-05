/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Intent

/**
 * The installer's "confirm" intent (STATUS_PENDING_USER_ACTION) is launched with our identity, so it must never
 * point back into Hearthpane: a forged status broadcast could otherwise open our non-exported screens (found
 * 2026-12-05; the receivers are now not exported too). Pure.
 */
internal object InstallConfirmIntent {
  fun safe(intent: Intent, ownPackage: String): Boolean = safe(intent.component?.packageName, intent.`package`, ownPackage)

  fun safe(componentPackage: String?, targetPackage: String?, ownPackage: String): Boolean =
      componentPackage != ownPackage && targetPackage != ownPackage
}
