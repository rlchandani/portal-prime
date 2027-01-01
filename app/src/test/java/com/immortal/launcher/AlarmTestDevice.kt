/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.io.File
import java.nio.file.Files
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

/**
 * A Portal for alarm tests: real receivers, schedulers and saved settings over a fake AlarmManager that keeps one entry
 * per PendingIntent, as Android does. [reboot] forgets them all; preferences stay. Each settings write leaves a file in
 * [data], one second newer than the write before.
 */
internal class AlarmTestDevice {
  data class Entry(val action: String, val type: Int, val atMs: Long, val intent: Intent)

  val armed = linkedMapOf<Int, Entry>()
  val effects = mutableListOf<String>()
  /** Written to Settings.Secure. Reads still answer 0, so writing 0 there is skipped as unchanged. */
  val secureInts = mutableMapOf<String, Int>()
  var elapsedMs = 1_000_000L
  var boot = 1
  var interactive = true
  val prefs = mutableMapOf<String, ScreensaverTestPrefs>()
  val context: Context = Mockito.mock(Context::class.java)
  private val data: File = Files.createTempDirectory("alarm-device").toFile().also { it.deleteOnExit() }
  private var fileTime = 1_700_000_000_000L
  private val clockTimes = java.util.IdentityHashMap<AlarmManager.AlarmClockInfo, Long>()
  private val live = mutableMapOf<Int, PendingIntent>()
  private val codes = java.util.IdentityHashMap<PendingIntent, Pair<Int, Intent>>()

  init {
    val alarms = Mockito.mock(AlarmManager::class.java)
    val power = Mockito.mock(PowerManager::class.java)
    val lock = Mockito.mock(PowerManager.WakeLock::class.java)
    val admin = Mockito.mock(DevicePolicyManager::class.java)
    `when`(context.applicationContext).thenReturn(context)
    `when`(context.dataDir).thenReturn(data)
    `when`(context.packageName).thenReturn("com.immortal.launcher")
    `when`(context.contentResolver).thenReturn(Mockito.mock(ContentResolver::class.java))
    `when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenAnswer { prefs(it.getArgument(0)) }
    `when`(context.getSystemService(AlarmManager::class.java)).thenReturn(alarms)
    `when`(context.getSystemService(PowerManager::class.java)).thenReturn(power)
    `when`(context.getSystemService(DevicePolicyManager::class.java)).thenReturn(admin)
    `when`(context.getSystemService(NotificationManager::class.java)).thenReturn(Mockito.mock(NotificationManager::class.java))
    `when`(power.isInteractive).thenAnswer { interactive }
    `when`(power.newWakeLock(Mockito.anyInt(), Mockito.anyString())).thenReturn(lock)
    Mockito.doAnswer { effects += "wake"; null }.`when`(lock).acquire(Mockito.anyLong())
    `when`(admin.isAdminActive(Mockito.any(ComponentName::class.java))).thenReturn(true)
    Mockito.doAnswer { effects += "lock"; null }.`when`(admin).lockNow()
    Mockito.doAnswer { effects += "activity"; null }.`when`(context).startActivity(Mockito.any(Intent::class.java))
    val exact = Answer<Any?> { set(it.getArgument(0), it.getArgument(1), it.getArgument(2)); null }
    Mockito.doAnswer(exact).`when`(alarms)
        .setExactAndAllowWhileIdle(Mockito.anyInt(), Mockito.anyLong(), Mockito.any(PendingIntent::class.java))
    Mockito.doAnswer { call ->
      set(AlarmManager.RTC_WAKEUP, clockTimes.getValue(call.getArgument(0)), call.getArgument(1)); null
    }.`when`(alarms).setAlarmClock(Mockito.any(AlarmManager.AlarmClockInfo::class.java), Mockito.any(PendingIntent::class.java))
    Mockito.doAnswer { call ->
      val code = codes[call.getArgument<PendingIntent>(0)]?.first
      armed.remove(code)
      null
    }.`when`(alarms).cancel(Mockito.any(PendingIntent::class.java))
  }

  fun prefs(name: String): ScreensaverTestPrefs = prefs.getOrPut(name) { opened(name) }

  /** What Android has read of [name]. Its file stays as it is, so nothing here means: read as empty. */
  fun put(name: String, vararg values: Pair<String, Any?>) {
    prefs[name] = opened(name, values.toMap())
  }

  private fun opened(name: String, values: Map<String, Any?> = emptyMap()) = ScreensaverTestPrefs(values) {
    file(name).parentFile!!.mkdirs()
    file(name).writeText("<map>\n</map>\n")
    fileTime += 1_000L
    check(file(name).setLastModified(fileTime))
  }

  fun file(name: String) = File(data, "shared_prefs/$name.xml")

  /** [name]'s file, if there is one, is damaged: [text] is left of it. Its time stays, and Android reads it as empty. */
  fun damageFile(name: String, text: String = "") {
    val file = file(name)
    if (file.exists()) {
      val time = file.lastModified()
      file.writeText(text)
      check(file.setLastModified(time))
    }
    put(name)
  }

  private fun set(type: Int, atMs: Long, p: PendingIntent) {
    val (code, intent) = codes.getValue(p)
    armed[code] = Entry(intent.action.orEmpty(), type, atMs, intent)
  }

  /** AlarmManager is empty after a reboot, and so is this process's memory. */
  fun reboot() {
    armed.clear(); live.clear(); boot++; elapsedMs = 20_000L; SunriseReceiver.waits = false
    AlarmRinging.dismissForTest(); WakeLightState.ended(); AlarmRefusals.clearForTest()
    UnreadableFiles.restartForTest()
    // Opened anew by the next process, which then looks at its file again.
    prefs[AlarmLedgerStore.PREFS] = opened(AlarmLedgerStore.PREFS, prefs(AlarmLedgerStore.PREFS).all.toMap())
  }

  fun snooze(id: Int = MoreAlarms.MAIN_ID): Entry? = armed[AlarmScheduler.snoozeRequestCode(id)]
  fun alarm(id: Int = MoreAlarms.MAIN_ID): Entry? = armed[AlarmScheduler.requestCode(id)]

  fun ledger(): AlarmLedger = AlarmLedgerStore.load(context)

  /** Delivers [id]'s alarm (or snooze), as AlarmManager would. */
  fun deliver(id: Int = MoreAlarms.MAIN_ID, action: String = AlarmScheduler.ACTION_FIRE, label: String? = null,
      dueMs: Long = System.currentTimeMillis()) {
    armed.remove(if (action == AlarmScheduler.ACTION_FIRE) AlarmScheduler.requestCode(id) else AlarmScheduler.snoozeRequestCode(id))
    val intent = Mockito.mock(Intent::class.java)
    `when`(intent.action).thenReturn(action)
    `when`(intent.getIntExtra(AlarmRinging.EXTRA_ID, MoreAlarms.MAIN_ID)).thenReturn(id)
    `when`(intent.getLongExtra(AlarmLateness.EXTRA_DUE, 0L)).thenReturn(dueMs)
    `when`(intent.getStringExtra(AlarmRingActivity.EXTRA_LABEL)).thenReturn(label)
    AlarmReceiver().onReceive(context, intent)
  }

  fun use(block: AlarmTestDevice.() -> Unit) {
    AlarmRinging.dismissForTest(); WakeLightState.ended(); PinnedAppScreensaver.release(); AlarmRefusals.clearForTest()
    SleepSchedulerMemory.forget()
    val self = this
    Mockito.mockStatic(Log::class.java).use {
      Mockito.mockStatic(SystemClock::class.java, Answer<Any?> { c ->
        if (c.method.name == "elapsedRealtime") elapsedMs else Mockito.RETURNS_DEFAULTS.answer(c)
      }).use {
        Mockito.mockStatic(Settings.Global::class.java, Answer<Any?> { c ->
          if (c.method.name == "getInt") boot else Mockito.RETURNS_DEFAULTS.answer(c)
        }).use {
          Mockito.mockStatic(Settings.Secure::class.java, Answer<Any?> { c ->
            if (c.method.name == "putInt") secureInts[c.arguments[1] as String] = c.arguments[2] as Int
            Mockito.RETURNS_DEFAULTS.answer(c)
          }).use {
            Mockito.mockStatic(Looper::class.java).use { mocks { try { self.block() } finally {
              AlarmRinging.dismissForTest(); WakeLightState.ended(); AlarmRefusals.clearForTest()
              SleepSchedulerMemory.forget()
              data.deleteRecursively()
            } } }
          }
        }
      }
    }
  }

  private fun mocks(block: () -> Unit) {
    Mockito.mockConstruction(Handler::class.java).use {
      // Never null on Android, and Kotlin checks that: without a name SettingsGuard gives up before it writes anything.
      Mockito.mockConstruction(ComponentName::class.java) { name, made ->
        val target = made.arguments()[1].let { (it as? Class<*>)?.name ?: it.toString() }
        `when`(name.flattenToShortString()).thenReturn("com.immortal.launcher/" + target.removePrefix("com.immortal.launcher"))
      }.use {
        Mockito.mockConstruction(NotificationChannel::class.java).use {
          Mockito.mockConstruction(Notification.Builder::class.java,
              Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)) { b, _ ->
            `when`(b.build()).thenReturn(Mockito.mock(Notification::class.java))
          }.use {
            Mockito.mockConstruction(Intent::class.java, Mockito.withSettings().defaultAnswer(Mockito.RETURNS_SELF)) { i, _ ->
              var action: String? = null
              `when`(i.setAction(Mockito.anyString())).thenAnswer { action = it.getArgument(0); i }
              `when`(i.action).thenAnswer { action }
            }.use {
              Mockito.mockStatic(PendingIntent::class.java, Answer<Any?> { c ->
                when (c.method.name) {
                  "getBroadcast" -> broadcast(c.arguments[1] as Int, c.arguments[2] as Intent, c.arguments[3] as Int)
                  "getActivity" -> Mockito.mock(PendingIntent::class.java)
                  else -> Mockito.RETURNS_DEFAULTS.answer(c)
                }
              }).use {
                Mockito.mockConstruction(AlarmManager.AlarmClockInfo::class.java) { info, made ->
                  clockTimes[info] = made.arguments()[0] as Long
                }.use { block() }
              }
            }
          }
        }
      }
    }
  }

  private fun broadcast(code: Int, intent: Intent, flags: Int): PendingIntent? {
    if (flags and PendingIntent.FLAG_NO_CREATE != 0) return live[code]
    val p = live.getOrPut(code) {
      Mockito.mock(PendingIntent::class.java).also { mock ->
        Mockito.doAnswer { live.remove(code); null }.`when`(mock).cancel()
      }
    }
    codes[p] = code to intent
    return p
  }
}
