/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.MutableStateFlow
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

/**
 * A Portal for reminder alerts: the real [ReminderAlerts] over a main thread, a clock and saved preferences of its own.
 * While it is [asleep] the time goes on and the main thread's waiting posts stand still, as on Android.
 */
internal class ReminderAlertsRig {
  private class Post(val task: Runnable, val atUptime: Long)

  private val portal = PrefsPortal()
  val context: Context = portal.context
  /** The wall clock. */
  var now = ReminderFixtures.NOW
  var screenOn = true
  var doze = false
  val log = mutableListOf<String>()
  /** Every announcement, in order: when, and which moment. */
  val announced = mutableListOf<Pair<Long, ReminderMoment>>()
  private var uptime = 1_000_000L
  private var slept = 0L
  private var posts = listOf<Post>()
  private val folder: File = Files.createTempDirectory("reminder-alerts").toFile()

  init {
    val power = Mockito.mock(PowerManager::class.java)
    `when`(power.isInteractive).thenAnswer { screenOn }
    `when`(power.isDeviceIdleMode).thenAnswer { doze }
    `when`(context.getSystemService(PowerManager::class.java)).thenReturn(power)
    `when`(context.filesDir).thenReturn(folder)
  }

  /** The saved reminders, without telling [ReminderAlerts]. */
  fun save(vararg reminders: Reminder) {
    (ReminderStore.state as MutableStateFlow<ReminderState>).value = ReminderState(reminders.associateBy { it.id })
  }

  /** An edit on this Portal, another one or the phone: saved, then told. */
  fun edit(vararg reminders: Reminder) { save(*reminders); ReminderAlerts.onChanged(); pass(0L) }

  fun start() { ReminderAlerts.start(context); pass(0L) }

  /** The process ends and starts again: nothing it was waiting for is left. */
  fun restart() { endProcess(); start() }

  fun endProcess() { posts = emptyList(); ReminderAlerts.restartForTest() }

  /** [ms] pass while the Portal is awake. */
  fun pass(ms: Long) {
    val end = uptime + ms
    while (true) {
      val next = posts.filter { it.atUptime <= end }.minByOrNull { it.atUptime } ?: break
      posts = posts - next
      val step = (next.atUptime - uptime).coerceAtLeast(0L)
      now += step
      uptime += step
      next.task.run()
      look()
    }
    now += end - uptime
    uptime = end
  }

  /** [ms] pass while the Portal sleeps. */
  fun asleep(ms: Long) { now += ms; slept += ms }

  /** The clock jumps by [ms], and Android tells it. */
  fun clockJumps(ms: Long) { now += ms; ReminderAlerts.onChanged(); pass(0L) }

  private fun look() {
    val shown = ReminderAlerts.alert.value ?: return
    val seen = shown.shownAtMs to shown.moment
    if (announced.lastOrNull() != seen) announced += seen
  }

  private fun handle(name: String, args: Array<Any?>): Any? = when (name) {
    "post" -> { posts = posts + Post(args[0] as Runnable, uptime); true }
    "postDelayed" -> { posts = posts + Post(args[0] as Runnable, uptime + args[1] as Long); true }
    "removeCallbacks" -> { posts = posts.filter { it.task !== args[0] }; null }
    else -> null
  }

  fun use(block: ReminderAlertsRig.() -> Unit) {
    val self = this
    current = this
    Mockito.mockStatic(Log::class.java, Answer<Any?> { call -> log += call.arguments.joinToString(" "); 0 }).use {
      Mockito.mockStatic(Looper::class.java).use { Mockito.mockStatic(Process::class.java).use {
        Mockito.mockStatic(SystemClock::class.java, Answer<Any?> { call ->
          if (call.method.name == "elapsedRealtime") uptime + slept else uptime
        }).use {
          Mockito.mockConstruction(AtomicFile::class.java).use {
            // ReminderAlerts keeps the first Handler it makes, so that one serves every rig.
            Mockito.mockConstruction(Handler::class.java, Mockito.withSettings().defaultAnswer(Answer<Any?> { call ->
              current?.handle(call.method.name, call.arguments)
            })).use {
              ReminderStore.ensureLoaded(context)
              val who = ReminderAlerts.who
              try {
                ReminderStore.clock = { now }
                ReminderAlerts.who = { WhosThereUi() }
                ReminderAlerts.restartForTest()
                self.block()
              } finally {
                ReminderAlerts.restartForTest()
                ReminderAlerts.who = who
                ReminderStore.clock = System::currentTimeMillis
                save()
                current = null
                folder.deleteRecursively()
              }
            }
          }
        }
      } }
    }
  }

  private companion object {
    var current: ReminderAlertsRig? = null
  }
}
