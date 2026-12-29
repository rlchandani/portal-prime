/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** After a run: the [log] without the releases that are gone, and whether every release left still [waits]. */
internal data class OtaReleaseOutcome(val log: OtaReleaseLog, val missingLatest: Long?, val waits: Boolean)

/**
 * One automatic run over the releases whose wait is over, newest first. A release GitHub says is gone
 * ([OtaGoneException]) is dropped and the next one tried; any other failure ends the run and drops nothing.
 *
 * The feed's newest release is never dropped, only passed over until the next check ([OtaReleaseOutcome.missingLatest]):
 * the feed then either offers something else, or this one again with its wait still counted. `gone` gets each release
 * that is gone, and whether the newest one is known to be missing.
 */
internal object OtaReleaseRun {
  fun run(
      days: Int,
      latest: OtaManifest,
      log: OtaReleaseLog,
      missingLatest: Long?,
      gone: (release: OtaManifest, newestMissing: Boolean) -> Unit,
      attempt: (OtaChoice) -> Unit,
  ): OtaReleaseOutcome {
    var left = log
    var missing = missingLatest
    while (true) {
      val choice = OtaReleaseWait.choose(days, latest, left, missing) ?: return OtaReleaseOutcome(left, missing, waits = true)
      val version = choice.manifest.versionCode
      try {
        attempt(choice)
        return OtaReleaseOutcome(left, missing, waits = false)
      } catch (_: OtaGoneException) {
        gone(choice.manifest, version == latest.versionCode || missing == latest.versionCode)
      }
      // Without a wait there is nothing else to try.
      if (days <= OtaWaitConfig.NO_WAIT) return OtaReleaseOutcome(left, missing, waits = false)
      if (version == latest.versionCode) missing = version
      else left = left.copy(seen = left.seen.filter { it.manifest.versionCode != version })
    }
  }
}
