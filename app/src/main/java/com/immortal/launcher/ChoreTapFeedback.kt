/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What a chore tap on Home says when it didn't save; null when it did. */
internal object ChoreTapFeedback {
  const val TRY_AGAIN = "Couldn't save that chore. Try again."

  fun message(outcome: Result<ChoreResult>): String? {
    val result = outcome.getOrElse { return TRY_AGAIN }
    return when {
      result is ChoreResult.Ok -> null
      result is ChoreResult.Refused && result.code == "already_done" -> "That one's already done"
      else -> TRY_AGAIN
    }
  }
}
