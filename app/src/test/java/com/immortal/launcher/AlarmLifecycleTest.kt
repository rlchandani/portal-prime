/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Delivered alarms through the real receiver, scheduler, ledger and settings; only Android itself is faked. */
class AlarmLifecycleTest {
  private val device = AlarmTestDevice()

  private fun mainAlarm(minutesFromNow: Int, enabled: Boolean = true, days: Set<String> = emptySet()) {
    val c = Calendar.getInstance().apply { add(Calendar.MINUTE, minutesFromNow) }
    device.put("immortal_alarm", "enabled" to enabled, "hour" to c.get(Calendar.HOUR_OF_DAY),
        "minute" to c.get(Calendar.MINUTE), "label" to "Work", "days" to days)
  }

  @Test fun aRingOwnsTheScreenAndLightsItBeforeAnythingOpens() = device.use {
    mainAlarm(0)
    deliver()
    assertEquals(ScreenOwner.Owner.ALARM, ScreenOwner.current())
    assertEquals(listOf("wake", "activity"), effects)
    assertFalse("a one-time alarm is used up", AlarmConfig.load(context).enabled)
  }

  @Test fun aSnoozeComesBackAfterAReboot() = device.use {
    mainAlarm(0)
    deliver()
    AlarmRinging.snooze(context)
    assertEquals(elapsedMs + 9 * 60_000L, snooze()!!.atMs)
    reboot()
    AlarmScheduler.recover(context)
    val back = checkNotNull(snooze()) { "the snooze was lost" }
    assertTrue(back.atMs - elapsedMs in 8 * 60_000L..9 * 60_000L)
  }

  @Test fun anotherAlarmDoesNotCancelTheSnooze() = device.use {
    mainAlarm(0)
    deliver()
    AlarmRinging.snooze(context)
    // The main slot is off after a one-time ring, so "also wake me at 8" is saved there.
    AlarmConfig.save(context, AlarmConfig.load(context).copy(enabled = true, hour = 8))
    AlarmScheduler.reschedule(context)
    assertNotNull(snooze())
    assertNotNull(alarm())
    ToolsAlarmEdits.setTime(context, 9, 30)
    assertNotNull("moving an alarm keeps the snooze", snooze())
  }

  @Test fun turningTheAlarmOffEndsItsSnooze() = device.use {
    mainAlarm(0)
    deliver()
    AlarmRinging.snooze(context)
    ToolsAlarmEdits.setEnabled(context, false)
    assertNull(snooze())
    assertTrue(ledger().snoozes.isEmpty())
  }

  @Test fun aClockChangeKeepsTheSnoozeAndArmsEverything() = device.use {
    mainAlarm(60)
    AlarmScheduler.snooze(context, 0, "Work", 9)
    ClockChangeAlarms.rearm(android.content.Intent.ACTION_TIMEZONE_CHANGED, { AlarmScheduler.recover(context) }, {})
    assertNotNull(snooze()); assertNotNull(alarm())
  }

  @Test fun aClockSetWhileRingingDoesNotRingAgainAfterDismiss() = device.use {
    mainAlarm(0)
    deliver()
    AlarmScheduler.recover(context)
    assertNull("no second ring is waiting", snooze())
    AlarmRinging.dismiss(context)
    assertTrue(ledger().missed.isEmpty() && ledger().ringing == null)
  }

  @Test fun aRingNobodyAnswersEndsAndIsShownAsMissed() = device.use {
    mainAlarm(0)
    deliver()
    AlarmRinging.unanswered(context, AlarmRinging.current()!!)
    assertNull(ScreenOwner.current())
    assertEquals("Work", ledger().missed.single().label)
    assertNull(ledger().ringing)
  }

  @Test fun anOlderRingRunningOutLeavesTheNewerOneRinging() = device.use {
    val first = AlarmRinging.started(0, "Work")
    val second = AlarmRinging.started(1, "Gym", first.sinceMs + 60_000L)
    AlarmRinging.unanswered(context, first)
    assertEquals(second, AlarmRinging.ringing.value)
    assertTrue(ledger().missed.isEmpty())
  }

  @Test fun anAnsweredRingIsNotMissed() = device.use {
    mainAlarm(0)
    deliver()
    AlarmRinging.dismiss(context)
    assertTrue(ledger().missed.isEmpty())
    assertNull(ledger().ringing)
    reboot()
    AlarmScheduler.recover(context)
    assertTrue(ledger().missed.isEmpty())
  }

  private fun AlarmTestDevice.wasDue(minutesAgo: Int): Long {
    mainAlarm(-minutesAgo)
    val due = System.currentTimeMillis() - minutesAgo * 60_000L
    AlarmLedgerStore.edit(context) {
      it.armedFor(0, "Work", AlarmLedger.spec(AlarmConfig.load(context)), due, AlarmLedger.Moment(due - 1, 5L, boot))
    }
    reboot()
    return due
  }

  @Test fun aOneTimeAlarmMissedInAPowerCutIsReportedAndStaysOnForTomorrow() = device.use {
    val due = wasDue(minutesAgo = 30)
    AlarmScheduler.recover(context)
    assertEquals(due, ledger().missed.single().atMs)
    assertTrue(AlarmConfig.load(context).enabled)
    assertTrue("not rung late", alarm()!!.atMs > System.currentTimeMillis() + 60_000L)
  }

  @Test fun anAlarmDueMinutesAgoDuringAnOutageIsArmedForNow() = device.use {
    wasDue(minutesAgo = 3)
    AlarmScheduler.recover(context)
    assertTrue(alarm()!!.atMs <= System.currentTimeMillis())
    assertTrue(ledger().missed.isEmpty())
  }

  @Test fun anOverdueAlarmFromALostClockNeitherRingsNorSwitchesItselfOff() = device.use {
    mainAlarm(-120)
    deliver(dueMs = 7 * 60 * 60_000L) // armed while the clock said 1970
    assertNull(AlarmRinging.current())
    assertTrue(effects.isEmpty())
    assertTrue(AlarmConfig.load(context).enabled)
    assertTrue("never really due", ledger().missed.isEmpty())
    assertTrue(alarm()!!.atMs > System.currentTimeMillis())
  }

  @Test fun anOverdueSunriseLeavesADarkBedroomDark() = device.use {
    put("immortal_sunrise", "enabled" to true, "hour" to 7, "minute" to 0, "days" to emptySet<String>())
    val fire = org.mockito.Mockito.mock(android.content.Intent::class.java)
    org.mockito.Mockito.`when`(fire.action).thenReturn(SunriseScheduler.ACTION_FIRE)
    org.mockito.Mockito.`when`(fire.getLongExtra(AlarmLateness.EXTRA_DUE, 0L)).thenReturn(7 * 60 * 60_000L)
    SunriseReceiver().onReceive(context, fire)
    assertNull(WakeLightState.current())
    assertTrue(effects.isEmpty())
    assertTrue(SunriseConfig.load(context).enabled)
  }

  @Test fun aRoutineWaitsForTheAlarmAndTheSunriseLight() = device.use {
    assertFalse(RoutineScheduler.busy(context))
    AlarmRinging.started(0, "Work")
    assertTrue(RoutineScheduler.busy(context))
    RoutineScheduler.launch(context)
    assertTrue("nothing opens over the ring", effects.isEmpty())
    AlarmRinging.dismissForTest(); WakeLightState.started(20, true)
    assertTrue(RoutineScheduler.busy(context))
    RoutineScheduler.launch(context)
    assertTrue(effects.isEmpty())
  }

  @Test fun fullScreenCardsWaitForARingButNotForTheLight() = device.use {
    WakeLightState.started(20, true)
    assertFalse(ScreenOwner.cardsWait())
    AlarmRinging.started(0, "Work")
    assertTrue(ScreenOwner.cardsWait())
  }

  @Test fun theAlarmDipsForADoorbellOrTimerButIsNeverSilenced() {
    for (since in listOf(0L, 30_000L, 300_000L)) {
      val dipped = AlarmSound.gain(since, ducked = true)
      assertTrue(dipped > 0f && dipped < AlarmSound.gain(since) / 2)
    }
  }

  @Test fun theRingScreenSaysWhatIsWaitingWhileItStillMatters() {
    RingNotes.clearAll()
    RingNotes.put(RingNotes.DOORBELL, "Someone’s at the door", 60_000L, now = 0L)
    RingNotes.put(RingNotes.timerKey("a"), RingNotes.timerText("Pasta"), 600_000L, now = 1_000L)
    fun shown(at: Long) = RingNotes.shown(RingNotes.notes.value, at)
    assertEquals(listOf("Timer done: Pasta", "Someone’s at the door"), shown(2_000L))
    assertEquals("the visitor has gone", listOf("Timer done: Pasta"), shown(60_000L))
    RingNotes.put(RingNotes.DINNER, "Dinner’s ready", 30_000L, now = 2_000L)
    assertEquals("never more than fits above the buttons", RingNotes.MAX_SHOWN, shown(3_000L).size)
    RingNotes.clear(RingNotes.timerKey("a")) // stopped in another room
    assertFalse(shown(3_000L).any { "Pasta" in it })
    RingNotes.put(RingNotes.DINNER, "Dinner’s ready", remainingMs = null)
    assertFalse(shown(3_000L).any { "Dinner" in it })
    assertEquals("Timer done", RingNotes.timerText(""))
    RingNotes.clearAll()
  }

  @Test fun aWaitingCardComesBackOnlyWhileItIsRelevant() {
    val waiting = OverlayHold<String>(hostUp = true).offer("bell", "door", deadlineMs = 60_000L)
    assertTrue("the ring ended in time", waiting.expire(59_999L).shown)
    assertFalse("the ring outlasted it", waiting.expire(60_000L).shown)
  }

  @Test fun theEndOfARingClearsItsLines() = device.use {
    mainAlarm(0)
    deliver()
    RingNotes.put(RingNotes.DOORBELL, "Someone’s at the door", 60_000L)
    AlarmRinging.dismiss(context)
    assertTrue(RingNotes.notes.value.isEmpty())
  }

  @Test fun theScreenIsHeldForAsLongAsTheAlarmSounds() {
    assertEquals(10 * 60_000L, AlarmSound.AUTO_SILENCE_MS)
    assertTrue(AlarmRinging.RING_MS > AlarmSound.AUTO_SILENCE_MS)
    val ring = AlarmRinging.Ring(0, "Work", 0L)
    assertNotNull(AlarmRinging.active(ring, AlarmSound.AUTO_SILENCE_MS))
    assertNull(AlarmRinging.active(ring, AlarmRinging.RING_MS + 1))
  }

  @Test fun theChimeGrowsToTheChosenVolumeAndNeverPastIt() {
    assertTrue(AlarmSound.gain(0L) in 0.2f..0.5f)
    assertTrue(AlarmSound.gain(30_000L) > AlarmSound.gain(0L))
    assertEquals(1f, AlarmSound.gain(60_000L), 0f)
    assertEquals(1f, AlarmSound.gain(AlarmSound.AUTO_SILENCE_MS), 0f)
  }

  @Test fun theIdleScreenOffNeverActsDuringARing() = device.use {
    put("immortal_screensaver", "enabled" to true, "idle_sleep_min" to 30)
    AlarmRinging.started(0, "Work")
    SleepScheduler.onIdleElapsed(context)
    assertFalse("lock" in effects)
    AlarmRinging.dismissForTest(); WakeLightState.started(20, true)
    SleepScheduler.onIdleElapsed(context)
    assertFalse("lock" in effects)
    WakeLightState.ended()
    SleepScheduler.onIdleElapsed(context)
    assertTrue("lock" in effects)
  }

  @Test fun aSleepTimerThatRunsOutDuringARingWaits() = device.use {
    put("immortal_screensaver", "enabled" to true, "sleep_timer_enabled" to true, "pause_audio_on_sleep" to false,
        "close_app_on_sleep" to false)
    AlarmRinging.started(0, "Work")
    SleepScheduler.onSleepTimerElapsed(context)
    assertFalse("lock" in effects)
    assertTrue(SleepScheduler.sleepTimerEndsAtMs > System.currentTimeMillis())
    AlarmRinging.dismissForTest()
    SleepScheduler.onSleepTimerElapsed(context)
    assertTrue("lock" in effects)
  }

  @Test fun theSunriseLightDoesNotOpenOverARing() = device.use {
    put("immortal_sunrise", "enabled" to true, "hour" to 7, "minute" to 0, "days" to setOf("1", "2", "3", "4", "5", "6", "7"))
    AlarmRinging.started(0, "Work")
    val fire = org.mockito.Mockito.mock(android.content.Intent::class.java)
    org.mockito.Mockito.`when`(fire.action).thenReturn(SunriseScheduler.ACTION_FIRE)
    org.mockito.Mockito.`when`(fire.getLongExtra(AlarmLateness.EXTRA_DUE, 0L)).thenReturn(System.currentTimeMillis())
    SunriseReceiver().onReceive(context, fire)
    assertNull(WakeLightState.current())
    assertTrue(effects.isEmpty())
    AlarmRinging.dismissForTest()
    SunriseReceiver().onReceive(context, fire)
    assertNotNull(WakeLightState.current())
    assertEquals(listOf("wake", "activity"), effects)
  }

  /** [minutes] from now, once. */
  private fun once(minutes: Int): AlarmConfig.Config {
    val c = Calendar.getInstance().apply { add(Calendar.MINUTE, minutes) }
    return AlarmConfig.Config(true, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), "Work", emptySet())
  }

  /** Runs [save] in the middle of the next delivery, after the receiver read the alarm. */
  private fun AlarmTestDevice.duringTheRing(save: () -> Unit) {
    org.mockito.Mockito.doAnswer { save(); null }.`when`(context)
        .startActivity(org.mockito.Mockito.any(android.content.Intent::class.java))
  }

  @Test fun anotherAlarmSavedDuringItsRingStaysOnAndArmed() = device.use {
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(2, once(0))) }
    duringTheRing { MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(2, once(120))) } }
    deliver(2)
    assertTrue(MoreAlarms.find(context, 2)!!.config.enabled)
    assertTrue(alarm(2)!!.atMs > System.currentTimeMillis() + 60 * 60_000L)
  }

  @Test fun theMainAlarmSavedDuringItsRingStaysOnAndArmed() = device.use {
    AlarmConfig.save(context, once(0))
    duringTheRing { AlarmConfig.save(context, once(120)) }
    deliver()
    assertTrue(AlarmConfig.load(context).enabled)
    assertTrue(alarm()!!.atMs > System.currentTimeMillis() + 60 * 60_000L)
  }

  @Test fun anAlarmSavedJustBeforeItsOldRingArrivesStaysOnAndArmed() {
    for (armedAgain in listOf(false, true)) AlarmTestDevice().use {
      val due = System.currentTimeMillis()
      MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(2, once(0))) }
      AlarmLedgerStore.edit(context) {
        it.armedFor(2, "Work", AlarmLedger.spec(once(0)), due, AlarmLedger.Moment(due - 1, 5L, boot))
      }
      MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(2, once(120))) }
      if (armedAgain) AlarmScheduler.rescheduleMore(context)
      deliver(2, dueMs = due)
      assertTrue("armed again: $armedAgain", MoreAlarms.find(context, 2)!!.config.enabled)
      assertTrue(alarm(2)!!.atMs > System.currentTimeMillis() + 60 * 60_000L)
    }
  }

  @Test fun aOneTimeAlarmLeftAloneIsUsedUpByItsRing() = device.use {
    val due = System.currentTimeMillis()
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(2, once(0))) }
    AlarmLedgerStore.edit(context) {
      it.armedFor(2, "Work", AlarmLedger.spec(once(0)), due, AlarmLedger.Moment(due - 1, 5L, boot))
    }
    deliver(2, dueMs = due)
    assertFalse(MoreAlarms.find(context, 2)!!.config.enabled)
    assertNull(alarm(2))
  }

  /** Overlapping calls then arm one after the other, and the last one has read the newest list. */
  @Test fun theOtherAlarmsAreReadAndArmedUnderOneLock() = device.use {
    val alarms = context.getSystemService(android.app.AlarmManager::class.java)
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(2, once(120))) }
    val read = mutableListOf<Boolean>()
    val armed = mutableListOf<Boolean>()
    org.mockito.Mockito.doAnswer { call ->
      val name = call.getArgument<String>(0)
      if (name == MoreAlarms.PREFS) read += Thread.holdsLock(AlarmScheduler.moreLock)
      prefs(name)
    }.`when`(context).getSharedPreferences(org.mockito.Mockito.anyString(), org.mockito.Mockito.anyInt())
    org.mockito.Mockito.doAnswer { armed += Thread.holdsLock(AlarmScheduler.moreLock); alarms }
        .`when`(context).getSystemService(android.app.AlarmManager::class.java)
    AlarmScheduler.rescheduleMore(context)
    assertNotNull(alarm(2))
    assertEquals(listOf(true), read)
    assertTrue(armed.isNotEmpty() && armed.all { it })
  }

  /** Runs [save] just before [name]'s settings are opened for the [nth] time from now. */
  private fun AlarmTestDevice.beforeRead(name: String, nth: Int, save: () -> Unit) {
    val left = java.util.concurrent.atomic.AtomicInteger(nth)
    org.mockito.Mockito.doAnswer { call ->
      val opened = call.getArgument<String>(0)
      if (opened == name && left.decrementAndGet() == 0) save()
      prefs(opened)
    }.`when`(context).getSharedPreferences(org.mockito.Mockito.anyString(), org.mockito.Mockito.anyInt())
  }

  /** Both alarms were due three minutes ago, while the Portal was off. */
  private fun AlarmTestDevice.bothWereDue() {
    val due = System.currentTimeMillis() - 3 * 60_000L
    val late = once(-3)
    AlarmConfig.save(context, late)
    MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(2, late)) }
    val before = AlarmLedger.Moment(due - 1, 5L, boot)
    AlarmLedgerStore.edit(context) {
      it.armedFor(0, "Work", AlarmLedger.spec(late), due, before).armedFor(2, "Work", AlarmLedger.spec(late), due, before)
    }
    reboot()
  }

  @Test fun lateAlarmsLeftAloneStillRingAtOnce() = device.use {
    bothWereDue()
    AlarmScheduler.recover(context)
    assertTrue(alarm()!!.atMs <= System.currentTimeMillis())
    assertTrue(alarm(2)!!.atMs <= System.currentTimeMillis())
  }

  @Test fun anotherAlarmSavedWhileItsLateRingIsRecoveredGetsItsNewTime() = device.use {
    bothWereDue()
    // The first read decides what is late, the second one arms.
    beforeRead(MoreAlarms.PREFS, nth = 2) { MoreAlarms.edit(context) { listOf(MoreAlarms.Alarm(2, once(120))) } }
    AlarmScheduler.recover(context)
    assertTrue(alarm(2)!!.atMs > System.currentTimeMillis() + 60 * 60_000L)
    assertTrue("the main alarm is still late", alarm()!!.atMs <= System.currentTimeMillis())
  }

  @Test fun theMainAlarmSavedWhileItsLateRingIsRecoveredGetsItsNewTime() = device.use {
    bothWereDue()
    beforeRead(AlarmConfig.PREFS, nth = 2) { AlarmConfig.save(context, once(120)) }
    AlarmScheduler.recover(context)
    assertTrue(alarm()!!.atMs > System.currentTimeMillis() + 60 * 60_000L)
    assertTrue("the other alarm is still late", alarm(2)!!.atMs <= System.currentTimeMillis())
  }

  @Test fun theMainAlarmIsReadAndArmedUnderItsLock() = device.use {
    AlarmConfig.save(context, once(120))
    val alarms = context.getSystemService(android.app.AlarmManager::class.java)
    var read = false
    val mainArmed = mutableListOf<Boolean>()
    beforeRead(AlarmConfig.PREFS, nth = 1) { read = Thread.holdsLock(AlarmConfig.lock) }
    org.mockito.Mockito.doAnswer {
      // The other alarms follow under their own lock, never under both.
      if (Thread.holdsLock(AlarmScheduler.moreLock)) assertFalse(Thread.holdsLock(AlarmConfig.lock))
      else mainArmed += Thread.holdsLock(AlarmConfig.lock)
      alarms
    }.`when`(context).getSystemService(android.app.AlarmManager::class.java)
    AlarmScheduler.reschedule(context)
    assertTrue(read)
    assertNotNull(alarm())
    assertTrue(mainArmed.isNotEmpty() && mainArmed.all { it })
  }

  @Test fun aSaveFromAnotherThreadWaitsForTheSwitchOff() {
    val prefs = ScreensaverTestPrefs()
    val rang = AlarmConfig.Config(true, 7, 0, "Work", emptySet())
    val later = rang.copy(hour = 8)
    var saving: Thread? = null
    var opened = 0
    org.mockito.Mockito.`when`(prefs.context.getSharedPreferences(AlarmConfig.PREFS, android.content.Context.MODE_PRIVATE)).thenAnswer {
      // Opened twice by the switch-off: to compare, then to write. The save arrives in between.
      if (saving == null && ++opened == 2) {
        saving = Thread { AlarmConfig.save(prefs.context, later) }.also { it.start(); it.join(200L) }
      }
      prefs
    }
    prefs.edit().putBoolean("enabled", true).putInt("hour", 7).putInt("minute", 0).putString("label", "Work").apply()
    AlarmConfig.turnOffIfStill(prefs.context, rang)
    saving!!.join(5_000L)
    assertEquals(later, AlarmConfig.load(prefs.context))
  }

  @Test fun noAlarmLockIsHeldWhileTheRingOpens() = device.use {
    AlarmConfig.save(context, once(0))
    var held: Boolean? = null
    duringTheRing { held = Thread.holdsLock(AlarmConfig.lock) || Thread.holdsLock(AlarmScheduler.moreLock) }
    deliver()
    assertEquals(false, held)
    assertFalse("used up", AlarmConfig.load(context).enabled)
  }
}
