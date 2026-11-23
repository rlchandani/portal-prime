/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake.capture

/**
 * The immutable progress through a *Teach Jarvis your voice* session: which prompt is current, how many are left, and
 * which have been recorded. Every transition returns a new value (never mutates), so the UI holds one state and the
 * rules stay JVM-testable. The session always begins with consent ([consentGiven] false), because consent is asked
 * each time and never remembered (plan §3.2).
 */
internal data class WakeCaptureState(
    val prompts: List<WakeCapturePrompt>,
    val index: Int = 0,
    val recorded: List<String> = emptyList(),
    val consentGiven: Boolean = false,
) {
  /** The prompt the owner is on now, or null once every prompt is done. */
  val current: WakeCapturePrompt? get() = prompts.getOrNull(index)

  /** How many prompts have been passed (recording or skipping advances the index). */
  val completed: Int get() = index

  val total: Int get() = prompts.size

  /** True once the index has walked off the end: the session is finished. */
  val finished: Boolean get() = index >= prompts.size

  /** Record consent for this session. Until this is set no capture may run. */
  fun withConsent(): WakeCaptureState = copy(consentGiven = true)

  /**
   * The current take was accepted: remember its [takeId] and move to the next prompt. A redo simply never calls this
   * and re-records the same prompt, so no "redo" transition is needed — the index only moves on acceptance.
   */
  fun accept(takeId: String): WakeCaptureState {
    if (finished) return this
    return copy(index = index + 1, recorded = recorded + takeId)
  }

  /** Skip the current prompt without recording (e.g. the owner can't do that one right now). */
  fun skip(): WakeCaptureState = if (finished) this else copy(index = index + 1)
}
