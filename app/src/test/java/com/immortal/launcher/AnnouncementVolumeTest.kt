/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** A received announcement plays at full volume, then the room's own level comes back. */
class AnnouncementVolumeTest {
  private class FakeAudio(var level: Int, val max: Int = 7) : AnnouncementVolume.Audio {
    val sets = mutableListOf<Int>()
    override fun get(stream: Int) = level
    override fun max(stream: Int) = max
    override fun set(stream: Int, index: Int) { level = index; sets += index }
  }

  private val alarm = 4

  @Test fun quietRoomGoesToFullThenBackToItsLevel() {
    val audio = FakeAudio(level = 2)
    val volume = AnnouncementVolume(audio)
    volume.boost(alarm)
    assertEquals(7, audio.level)
    volume.restore()
    assertEquals(2, audio.level)
  }

  @Test fun aMutedRoomStillHearsItAndIsMutedAgainAfter() {
    val audio = FakeAudio(level = 0)
    AnnouncementVolume(audio).apply { boost(alarm); assertEquals(7, audio.level); restore() }
    assertEquals(0, audio.level)
  }

  @Test fun aSecondCallDuringTheBoostDoesNotRememberFullAsTheOldLevel() {
    val audio = FakeAudio(level = 3)
    val volume = AnnouncementVolume(audio)
    volume.boost(alarm)
    volume.boost(alarm)
    volume.restore()
    assertEquals(3, audio.level)
  }

  @Test fun someoneChangingTheVolumeMidAnnouncementKeepsTheirChoice() {
    val audio = FakeAudio(level = 3)
    val volume = AnnouncementVolume(audio)
    volume.boost(alarm)
    audio.level = 5 // a person turned it down with the volume keys
    volume.restore()
    assertEquals(5, audio.level)
  }

  @Test fun alreadyFullTouchesNothing() {
    val audio = FakeAudio(level = 7)
    AnnouncementVolume(audio).apply { boost(alarm); restore() }
    assertEquals(emptyList<Int>(), audio.sets)
  }

  /** The app ends during the announcement: a new process has only the saved level. */
  private fun nextStart(audio: FakeAudio, prefs: ScreensaverTestPrefs) =
      AnnouncementVolume(audio, AnnouncementVolume.Saved(prefs)).recover()

  @Test fun anAppThatEndedDuringTheAnnouncementPutsTheLevelBackAtItsNextStart() {
    for (level in listOf(0, 2)) {
      val audio = FakeAudio(level)
      val prefs = ScreensaverTestPrefs()
      AnnouncementVolume(audio, AnnouncementVolume.Saved(prefs)).boost(alarm)
      assertEquals(7, audio.level)
      nextStart(audio, prefs)
      assertEquals(level, audio.level)
      audio.level = 7 // a person likes it loud from now on
      nextStart(audio, prefs)
      assertEquals("put back once only", 7, audio.level)
    }
  }

  @Test fun aLevelChosenAfterTheAppEndedStays() {
    val audio = FakeAudio(level = 2)
    val prefs = ScreensaverTestPrefs()
    AnnouncementVolume(audio, AnnouncementVolume.Saved(prefs)).boost(alarm)
    audio.level = 5
    nextStart(audio, prefs)
    assertEquals(5, audio.level)
  }

  @Test fun anAnnouncementThatEndedNormallyLeavesNothingToPutBack() {
    val audio = FakeAudio(level = 2)
    val prefs = ScreensaverTestPrefs()
    AnnouncementVolume(audio, AnnouncementVolume.Saved(prefs)).apply { boost(alarm); restore() }
    audio.level = 7
    nextStart(audio, prefs)
    assertEquals(7, audio.level)
  }

  @Test fun theLevelIsSavedBeforeTheStreamIsLifted() {
    val prefs = ScreensaverTestPrefs()
    var savedFirst = false
    val audio = object : AnnouncementVolume.Audio {
      override fun get(stream: Int) = 2
      override fun max(stream: Int) = 7
      override fun set(stream: Int, index: Int) { savedFirst = prefs.all.isNotEmpty() }
    }
    AnnouncementVolume(audio, AnnouncementVolume.Saved(prefs)).boost(alarm)
    assertEquals(true, savedFirst)
  }

  /** An alarm can be what starts the app. The order of the start is read from the source: it needs a running Android. */
  @Test fun theLevelIsPutBackBeforeAnAlarmCanRing() {
    val app = listOf("src/main/java", "app/src/main/java").map { java.io.File(it, "com/immortal/launcher/ImmortalApp.kt") }
        .first { it.exists() }.readText()
    val recovered = app.indexOf("DinnerSpeaker.recoverVolume(this)")
    assertEquals(true, recovered >= 0 && recovered < app.indexOf("AlarmScheduler.recover(this)"))
  }

  @Test fun restoreWithoutABoostIsANoOp() {
    val audio = FakeAudio(level = 3)
    AnnouncementVolume(audio).restore()
    assertEquals(emptyList<Int>(), audio.sets)
  }
}
