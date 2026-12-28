/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.youtube.YtSecureStore
import java.time.LocalDateTime
import java.time.ZoneId

/** Shared values for the room-picture tests. Everything here is made up. */
internal object RoomLookFixtures {
  val zone: ZoneId = ZoneId.of("America/New_York")
  val nights = RoomLookQuiet(on = true, startMin = 22 * 60, endMin = 8 * 60)
  val mark: String = checkNotNull(RoomLookPairing.mark("https://ha.example", "fixture-token"))
  const val HOOK = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
  const val USER = "aaaabbbbccccddddeeeeffff00001111"
  const val BUTTON = "input_button.portal_picture"
  val target: RoomLookTarget = checkNotNull(RoomLookTarget.of("https://ha.example", HOOK))
  val pairing: RoomLookPairing = checkNotNull(RoomLookPairing.of(target, USER, mark, BUTTON))
  val person = RoomLookPerson(held = true, remoteQuiet = true, appUpMs = CallInPerson.REMOTE_QUIET_MS)

  const val BOOT = 7
  const val UP = 50_000_000L

  /** [clock] on a summer day in [zone], [upMs] after the Portal started. */
  fun at(clock: String, upMs: Long = UP, boot: Int = BOOT): RoomLookMoment =
      RoomLookMoment(LocalDateTime.parse("2026-06-15T$clock:00").atZone(zone).toInstant().toEpochMilli(), upMs, boot)

  fun RoomLookMoment.plus(ms: Long): RoomLookMoment = copy(wallMs = wallMs + ms, elapsedMs = elapsedMs + ms)

  /** Everything as it must be for a picture. */
  val fine = RoomLookFacts(cameraGranted = true, inFront = true, screenAwake = true, screenBright = true, inCall = false,
      jarvisTalking = false, alarm = false, kidsMode = false, guestMode = false, recognitionPaused = false, quiet = nights, haMark = mark,
      zone = zone)

  /** [broken]: neither reads nor writes. [unreadable]: writes still work, which is what makes it dangerous. */
  class MemoryStore(var text: String? = null, var broken: Boolean = false, var unreadable: Boolean = false) : YtSecureStore {
    override fun load(): String? { if (broken || unreadable) throw IllegalStateException("key gone"); return text }
    override fun save(text: String) { if (broken) throw IllegalStateException("key gone"); this.text = text }
    override fun clear() { if (broken) throw IllegalStateException("key gone"); text = null; unreadable = false }
  }

  fun repository(store: MemoryStore = MemoryStore()) = RoomLookRepository(store) {}
}
