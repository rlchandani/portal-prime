/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.util.TimeZone

/** An announcement reaches this room: what is known about the room, and which sound the decision asks for. */
internal object DinnerArrival {
  fun policy(context: Context, receive: Boolean, speak: Boolean, chime: ChimeConfig.Settings, nowMs: Long, zone: TimeZone,
      voice: (Context) -> Boolean = { DinnerSpeaker.ttsAvailable(it) }): DinnerReceivePolicy =
      DinnerReceivePolicy(receive, speak, DinnerQuiet.isQuiet(chime, nowMs, zone), voice(context),
          inCall = CallNow.here(context), chimeAudible = chime.volume > 0)

  /** [lifted]: at full volume, with the voice or without. [besideACall]: one chime as the room is set. */
  fun sound(delivery: DinnerDelivery, lifted: (speak: Boolean) -> Unit, besideACall: () -> Unit) {
    if (!delivery.chime) return
    if (delivery.loud) lifted(delivery.speak) else besideACall()
  }
}
