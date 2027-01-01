/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** What the asked Portal does with an incoming [IntercomAskWire.Request]. Pure (IntercomAskInboxTest). */
internal object IntercomAskInbox {
  enum class Decision { SHOW, DUPLICATE, BUSY, NO_MIC, IGNORE }

  /** Nobody can be asked now: the microphone is taken, or the sheet and Allow would end a call, ours or another app's. */
  fun busy(claimed: Boolean, ourCall: Boolean, otherCall: Boolean): Boolean = claimed || ourCall || otherCall

  /**
   * Allow was tapped. What may have changed since the sheet opened is asked again: [refuse] with the true reason, or
   * [start]. True only when it starts, and only then may Home come to the front: over a call that would end the call.
   */
  fun allow(busy: Boolean, ready: Boolean, refuse: (IntercomAskWire.Answer.Kind) -> Unit, start: () -> Unit): Boolean {
    if (busy || !ready) {
      refuse(if (busy) IntercomAskWire.Answer.Kind.BUSY else IntercomAskWire.Answer.Kind.NO_MIC)
      return false
    }
    start()
    return true
  }

  /** What the sheet does with the tap: it closes either way. */
  fun tapped(allow: () -> Boolean, home: () -> Unit, close: () -> Unit) {
    if (allow()) home()
    close()
  }

  fun decide(
      req: IntercomAskWire.Request,
      signedFrom: String,
      selfId: String?,
      showingSid: String?,
      onAirSid: String?,
      micBusy: Boolean,
      micAllowed: Boolean,
  ): Decision = when {
    selfId == null || !req.isFor(selfId) -> Decision.IGNORE
    // The bus signature names the sender; a body claiming another room is dropped.
    req.from != signedFrom -> Decision.IGNORE
    req.sid == showingSid || req.sid == onAirSid -> Decision.DUPLICATE
    showingSid != null || onAirSid != null || micBusy -> Decision.BUSY
    !micAllowed -> Decision.NO_MIC
    else -> Decision.SHOW
  }
}
