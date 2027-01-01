/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** A call that begins during an announcement ends its voice and the raised volume. */
class AnnouncementHushTest {
  private val log = mutableListOf<String>()
  private var now = 0L
  private var callFrom = Long.MAX_VALUE
  private val due = mutableListOf<Pair<Long, () -> Unit>>()

  private fun play(voice: Boolean = true) {
    val hush = AnnouncementHush({ delayMs, block -> due += (now + delayMs) to block }, { now >= callFrom }, { log += "give back at $now" })
    hush.begin(1_300L, 9_000L, if (voice) ({ log += "speak"; { log += "silence at $now" } }) else null)
    while (due.isNotEmpty()) {
      val next = due.minByOrNull { it.first }!!
      due.remove(next)
      now = next.first
      next.second()
    }
  }

  @Test fun withoutACallItSpeaksToItsEnd() {
    play()
    assertEquals(listOf("speak"), log)
  }

  @Test fun aCallDuringTheVoiceSilencesItAtOnce() {
    callFrom = 4_100L
    play()
    assertEquals(listOf("speak", "silence at 4250", "give back at 4250"), log)
  }

  @Test fun aCallBeforeTheFirstWordLeavesItUnspoken() {
    callFrom = 1_100L
    play()
    assertEquals(listOf("give back at 1250"), log)
  }

  @Test fun aChimeAloneGivesTheVolumeBackToo() {
    callFrom = 600L
    play(voice = false)
    assertEquals(listOf("give back at 750"), log)
  }
}
