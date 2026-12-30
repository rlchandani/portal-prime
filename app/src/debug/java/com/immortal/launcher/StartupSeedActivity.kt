/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import java.io.File
import org.json.JSONObject

/**
 * Debug-only, emulator-only: replaces this app's list, chores and reminders with full made-up ones, then ends the process,
 * so the next cold start reads them. Nothing is announced to other Portals and no reminder comes due within 300 days.
 *
 *     adb -s <emulator> shell am start -n com.immortal.launcher.debug/com.immortal.launcher.StartupSeedActivity
 *
 * Then, per run: `am force-stop com.immortal.launcher.debug`, start HomeActivity, wait 8 s, `logcat -d -s StartupTimes`.
 */
class StartupSeedActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (Build.HARDWARE !in EMULATORS) {
      Log.w(StartupTimes.TAG, "seed refused: not an emulator")
      finish()
      return
    }
    val now = System.currentTimeMillis()
    val files = mapOf(
        "household_list.json" to HouseholdListCodec.encodeState(list(now)),
        "household_chores.json" to ChoreCodec.encodeState(chores(ChoreStore.today())),
        "household_reminders.json" to ReminderCodec.encodeState(reminders(now)))
    files.forEach { (name, json) -> write(name, json) }
    Log.i(StartupTimes.TAG, "seeded ${files.size} files")
    finishAndRemoveTask()
    // Before anything in this process can save its older copy over them.
    Process.killProcess(Process.myPid())
  }

  private fun write(name: String, json: JSONObject) =
      File(filesDir, name).writeBytes(json.toString().toByteArray(Charsets.UTF_8))

  private fun list(now: Long): HouseholdListState = HouseholdListState((1..HouseholdListOps.MAX_ITEMS).map { n ->
    val text = "Made-up list entry number $n"
    val stamp = Stamp(now - n * 1_000L, BY)
    HouseholdItem(HouseholdListText.idFor(text), TextReg(text, stamp, stamp.at), Reg(n % 3 == 0, stamp),
        Reg(n.toDouble(), stamp), stamp)
  }.associateBy { it.id })

  private fun chores(today: Int): ChoreState {
    val kids = (1..ChoreLimits.MAX_KIDS).map { n ->
      ChoreKid("kid00$n", "Kid $n", ChoreAvatars.all[n], n % ChoreLimits.COLORS, goal = 20, reward = "Treat", seq = 1L, by = BY)
    }
    val chores = (1..ChoreLimits.MAX_CHORES).map { n ->
      Chore("chore$n", "Chore $n", "bed", null, 1, ChoreSchedule.Daily, needsOk = false, seq = 1L, by = BY)
    }
    val ticks = (0 until ChoreLimits.MAX_TICKS).map { n ->
      ChoreTick("tick$n", chores[n % chores.size].id, kids[n % kids.size].id, today - n % TICK_DAYS, 1, TickStatus.AWARDED,
          seq = 1L, by = BY)
    }
    return ChoreState(kids.associateBy { it.id }, chores.associateBy { it.id }, ticks.associateBy { it.id })
  }

  private fun reminders(now: Long): ReminderState = ReminderState((1..ReminderLimits.MAX_LIVE).map { n ->
    Reminder("reminder$n", "Made-up reminder number $n", null, "", if (n % 2 == 0) now + FAR_MS + n * 60_000L else null,
        done = false, private = false, createdBy = BY, createdMs = now, seq = 1L, by = BY)
  }.associateBy { it.id })

  private companion object {
    val EMULATORS = setOf("ranchu", "goldfish")
    const val BY = "Test"
    const val TICK_DAYS = 28
    const val FAR_MS = 300L * 24 * 60 * 60_000
  }
}
