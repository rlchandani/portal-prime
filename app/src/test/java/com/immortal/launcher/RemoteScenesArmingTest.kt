/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.Calendar
import java.util.SimpleTimeZone
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.stubbing.Answer

/** Which saved scenes get their alarm, and which alarms still run their scene when they arrive. */
class RemoteScenesArmingTest {
  private val minute = 60_000L
  /** Friday 8 January 2027, 7:00 of this machine's own time zone, which the scenes use. */
  private val seven = Calendar.getInstance().apply { clear(); set(2027, Calendar.JANUARY, 8, 7, 0, 0) }.timeInMillis
  private val tomorrow = Calendar.getInstance().apply { clear(); set(2027, Calendar.JANUARY, 9, 7, 0, 0) }.timeInMillis
  private val everyDay = JSONArray((1..7).toList())

  private fun schedule(days: Any = everyDay): JSONObject =
      JSONObject().put("enabled", true).put("hour", 7).put("minute", 0).put("days", days)
  private fun scene(id: String, schedule: JSONObject = schedule()): JSONObject = JSONObject().put("id", id).put("name", "Scene $id")
      .put("steps", JSONArray().put(JSONObject().put("type", "wait").put("ms", 10))).put("schedule", schedule)
  private fun damaged(id: String): JSONObject = scene(id).put("steps", JSONArray().put(JSONObject().put("type", "gone")))

  private class Platform(val context: Context, val file: File) {
    /** Each alarm's scene, time and the planned time it carries. */
    val armed = mutableListOf<Triple<String, Long, Long>>()
    /** The planned time by the clock since start that each of [armed] carries. */
    val armedReal = mutableListOf<Long>()
    /** Now, by the clock since start. */
    var real = 5 * 60 * 60_000L
    /** How often the Portal has started. */
    var boot = 3
    val cancelled = mutableListOf<String>()
    val log = mutableListOf<String>()
    val ran = mutableListOf<String>()

    fun arrive(id: String, planned: Long?, now: Long, plannedReal: Long? = null): Unit =
        RemoteScenes.arrived(context, id, planned, plannedReal, now) { ran += it.getString("id") }

    /** The alarm armed last arrives, with what it carries. */
    fun arriveArmed(now: Long): Unit = armed.last().let { arrive(it.first, it.third, now, armedReal.last()) }
  }

  private fun withScenes(vararg scenes: JSONObject, block: (Platform) -> Unit) {
    val directory = Files.createTempDirectory("scene-arming-test").toFile()
    val file = directory.resolve("remote-companion.json")
    file.writeText(JSONObject().put("scenes", JSONArray(scenes.toList())).toString())
    val context = Mockito.mock(Context::class.java)
    val platform = Platform(context, file)
    val extras = mutableMapOf<Any?, MutableMap<String, Any?>>()
    val intents = mutableMapOf<Any?, Any>()
    val alarms = Mockito.mock(AlarmManager::class.java, Answer<Any?> { call ->
      val pending = call.arguments.lastOrNull()
      val carried = intents[pending]?.let { extras[it] }.orEmpty()
      when (call.method.name) {
        "setAndAllowWhileIdle" -> {
          platform.armed += Triple(carried["id"] as String, call.getArgument<Long>(1), carried["planned"] as Long)
          platform.armedReal += carried["planned_real"] as Long
        }
        "cancel" -> platform.cancelled += carried["id"] as String
      }
      null
    })
    val prefs = ScreensaverTestPrefs()
    Mockito.`when`(context.getSharedPreferences(SceneAlarmNotes.PREFS, Context.MODE_PRIVATE)).thenReturn(prefs)
    Mockito.`when`(context.noBackupFilesDir).thenReturn(directory)
    Mockito.`when`(context.getSystemService(Context.ALARM_SERVICE)).thenReturn(alarms)
    try {
      Mockito.mockConstruction(AtomicFile::class.java) { atomic, _ ->
        Mockito.`when`(atomic.openRead()).thenAnswer { FileInputStream(file) }
        Mockito.`when`(atomic.startWrite()).thenAnswer { FileOutputStream(file) }
        Mockito.doAnswer { it.getArgument<FileOutputStream>(0).close(); null }
            .`when`(atomic).finishWrite(Mockito.any(FileOutputStream::class.java))
      }.use { Mockito.mockStatic(Uri::class.java).use { Mockito.mockStatic(Log::class.java, Answer<Any?> { call ->
        platform.log += call.arguments.joinToString(" ")
        0
      }).use { Mockito.mockStatic(SystemClock::class.java, Answer<Any?> { platform.real }).use {
        Mockito.mockConstruction(Intent::class.java, Mockito.withSettings().defaultAnswer(Answer<Any?> { call ->
          if (call.method.name == "putExtra") extras.getOrPut(call.mock) { mutableMapOf() }[call.getArgument(0)] = call.getArgument(1)
          if (call.method.returnType == Intent::class.java) call.mock else Mockito.RETURNS_DEFAULTS.answer(call)
        })).use {
          Mockito.mockStatic(PendingIntent::class.java, Answer<Any?> { call ->
            val intent: Any = call.getArgument(2)
            Mockito.mock(PendingIntent::class.java).also { intents[it] = intent }
          }).use {
            Mockito.mockStatic(Settings.Global::class.java, Answer<Any?> { call ->
              if (call.method.name == "getInt") platform.boot else Mockito.RETURNS_DEFAULTS.answer(call)
            }).use { block(platform) }
          }
        }
      } } } }
    } finally { directory.deleteRecursively() }
  }

  @Test fun aDamagedSceneKeepsNoneOfTheOthersFromRunning() =
      withScenes(scene("first"), damaged("second"), scene("third")) { p ->
        RemoteScenes.rearm(p.context, seven - minute)
        assertEquals(listOf("first", "third"), p.armed.map { it.first })
        assertTrue(p.log.single(), "1 of 3" in p.log.single())
        assertTrue("No names in the log", "second" !in p.log.single())
      }

  @Test fun daysThatAreNoneCostOnlyTheirOwnScene() = withScenes(
      scene("a", schedule(days = JSONArray())), scene("b", schedule(days = JSONArray(listOf(8)))), scene("c", schedule(days = "daily")),
      scene("d")) { p ->
    RemoteScenes.rearm(p.context, seven - minute)
    assertEquals(listOf("d"), p.armed.map { it.first })
  }

  @Test fun ofTwoScenesWithOneIdTheFirstCounts() {
    val nine = schedule().put("hour", 9)
    withScenes(scene("same"), scene("same", nine)) { p ->
      RemoteScenes.rearm(p.context, seven - minute)
      assertEquals(listOf(seven), p.armed.map { it.second })
    }
  }

  @Test fun anAlarmCarriesItsPlannedTime() = withScenes(scene("morning")) { p ->
    RemoteScenes.rearm(p.context, seven - minute)
    assertEquals(listOf(Triple("morning", seven, seven)), p.armed)
  }

  @Test fun someMinutesLateItRunsAndTheNextIsArmed() {
    for (late in listOf(0L, 9 * minute, 10 * minute)) withScenes(scene("morning")) { p ->
      p.arrive("morning", seven, seven + late)
      assertEquals(listOf("morning"), p.ran)
      assertEquals(listOf(tomorrow), p.armed.map { it.second })
    }
  }

  @Test fun passedByAJumpOfTheClockItOnlyArmsTheNext() = withScenes(scene("morning")) { p ->
    p.arrive("morning", seven, seven + 11 * minute)
    p.arrive("morning", seven, seven + 5 * 60 * minute)
    assertEquals(emptyList<String>(), p.ran)
    assertEquals(listOf(tomorrow, tomorrow), p.armed.map { it.second })
  }

  /** Armed a day ahead, Android may bring it far later than some minutes. */
  @Test fun heldBackByAndroidItStillRunsForAnHour() = withScenes(scene("morning")) { p ->
    for ((late, runs) in listOf(25 * minute to 1, 60 * minute to 2, 61 * minute to 2)) {
      RemoteScenes.rearm(p.context, seven - 60 * minute)
      p.real += 60 * minute + late
      p.arriveArmed(seven + late)
      assertEquals("$late ms late", runs, p.ran.size)
      assertEquals(tomorrow, p.armed.last().second)
    }
  }

  @Test fun asLateByAJumpOfTheClockItDoesNotRun() = withScenes(scene("morning")) { p ->
    RemoteScenes.rearm(p.context, seven - 60 * minute)
    p.real += minute
    p.arriveArmed(seven + 25 * minute)
    assertEquals(emptyList<String>(), p.ran)
    assertEquals(tomorrow, p.armed.last().second)
  }

  /** The clock since start began again, so it says nothing about how late the alarm is. */
  @Test fun afterARestartOnlySomeMinutesLateRun() = withScenes(scene("morning")) { p ->
    RemoteScenes.rearm(p.context, seven - 60 * minute)
    p.real = minute
    p.arriveArmed(seven + 25 * minute)
    assertEquals(emptyList<String>(), p.ran)
    RemoteScenes.rearm(p.context, seven - 60 * minute)
    p.real = 30_000L
    p.arriveArmed(seven + 5 * minute)
    assertEquals(listOf("morning"), p.ran)
  }

  @Test fun anArrivingSceneLeavesTheAlarmOfAnotherAlone() = withScenes(scene("a"), scene("b")) { p ->
    p.arrive("a", seven, seven + minute)
    assertEquals("b is still on its way", listOf("a"), p.armed.map { it.first })
    p.arrive("b", seven, seven + 5 * minute)
    assertEquals(listOf("a", "b"), p.ran)
    assertEquals(listOf("a", "b"), p.armed.map { it.first })
  }

  /** Armed an hour ahead and then held back by Android: it is [late] by both clocks and has not arrived. */
  private fun heldBack(p: Platform, late: Long) {
    RemoteScenes.rearm(p.context, seven - 60 * minute)
    p.real += 60 * minute + late
  }

  /** The clock is corrected, or the app updated, which looks the same from here: only what is on disk is known. */
  @Test fun heldBackItKeepsItsTimeWhenAllAreArmedAnewAndRunsOnce() {
    for (correction in listOf(0L, 2_000L, -2_000L, 3 * minute)) withScenes(scene("morning")) { p ->
      heldBack(p, 25 * minute)
      val now = seven + 25 * minute + correction
      RemoteScenes.rearm(p.context, now)
      assertEquals("corrected by $correction", listOf(seven, seven), p.armed.map { it.second })
      assertEquals("and by the clock since start", 1, p.armedReal.distinct().size)
      p.arriveArmed(now + 1_000L)
      assertEquals(listOf("morning"), p.ran)
      assertEquals(tomorrow, p.armed.last().second)
      RemoteScenes.rearm(p.context, now + 2_000L)
      assertEquals("it has run, so it isn't held any more", tomorrow, p.armed.last().second)
    }
  }

  @Test fun theFirstAlarmArrivingAsWellDoesNotRunItTwice() = withScenes(scene("morning")) { p ->
    heldBack(p, 25 * minute)
    val real = p.armedReal.single()
    RemoteScenes.rearm(p.context, seven + 25 * minute)
    repeat(2) { p.arrive("morning", seven, seven + 25 * minute, real) }
    assertEquals(listOf("morning"), p.ran)
    assertEquals(tomorrow, p.armed.last().second)
  }

  /** Seven o'clock comes twice then, but it is the same morning. */
  @Test fun aSmallCorrectionBackJustAfterItRanDoesNotRunItAgain() = withScenes(scene("morning")) { p ->
    heldBack(p, 1_000L)
    p.arriveArmed(seven + 1_000L)
    RemoteScenes.rearm(p.context, seven - 2_000L)
    assertEquals(seven, p.armed.last().second)
    p.real += 2_000L
    p.arriveArmed(seven)
    assertEquals(listOf("morning"), p.ran)
    assertEquals(tomorrow, p.armed.last().second)
  }

  /** As when the clock was a day ahead by mistake: the right day has its run too. */
  @Test fun setBackByMuchItRunsAtItsTimeAgain() = withScenes(scene("morning")) { p ->
    heldBack(p, 0L)
    p.arriveArmed(seven)
    RemoteScenes.rearm(p.context, seven - 24 * 60 * minute + minute)
    p.real += 24 * 60 * minute - minute
    p.arriveArmed(seven)
    assertEquals(listOf("morning", "morning"), p.ran)
  }

  @Test fun jumpedOverByTheClockItMovesToItsNextDay() = withScenes(scene("morning")) { p ->
    RemoteScenes.rearm(p.context, seven - 60 * minute)
    p.real += minute
    RemoteScenes.rearm(p.context, seven + 25 * minute)
    assertEquals(tomorrow, p.armed.last().second)
    p.arrive("morning", seven, seven + 25 * minute, p.armedReal.first())
    assertEquals("nor does the first alarm run it", emptyList<String>(), p.ran)
  }

  @Test fun heldBackForMoreThanAnHourItMovesToItsNextDay() = withScenes(scene("morning")) { p ->
    heldBack(p, 61 * minute)
    RemoteScenes.rearm(p.context, seven + 61 * minute)
    assertEquals(tomorrow, p.armed.last().second)
  }

  /** Its alarm is gone with the power: that is not held back, even when the clock since start happens to fit. */
  @Test fun missedWhileThePortalWasOffItMovesToItsNextDay() = withScenes(scene("morning")) { p ->
    heldBack(p, 5 * minute)
    p.boot++
    RemoteScenes.rearm(p.context, seven + 5 * minute)
    assertEquals(tomorrow, p.armed.last().second)
  }

  /** 7:05 becomes 6:05, 7:05 in another zone, or 8:05. */
  @Test fun heldBackInANewTimeZoneOnlyItsOwnTimeOfDayCounts() {
    val home = TimeZone.getDefault()
    val hour = 60 * minute
    for ((moved, armed) in listOf(-hour to seven + hour, 0L to seven, hour to tomorrow - hour)) try {
      withScenes(scene("morning")) { p ->
        heldBack(p, 5 * minute)
        TimeZone.setDefault(SimpleTimeZone(home.getOffset(seven) + moved.toInt(), "elsewhere"))
        RemoteScenes.rearm(p.context, seven + 5 * minute)
        assertEquals("moved by $moved", armed, p.armed.last().second)
      }
    } finally { TimeZone.setDefault(home) }
  }

  @Test fun savingAnotherSceneLeavesTheOneHeldBack() = withScenes(scene("morning"), scene("other")) { p ->
    heldBack(p, 5 * minute)
    p.armed.clear()
    val same = scene("morning")
    val reordered = JSONObject()
    for (field in listOf("schedule", "steps", "name", "id")) reordered.put(field, same.get(field))
    RemoteScenes.replace(p.context, JSONArray().put(scene("other").put("name", "New name")).put(reordered), seven + 5 * minute)
    assertEquals(mapOf("other" to tomorrow, "morning" to seven), p.armed.associate { it.first to it.second })
  }

  @Test fun aSceneTakenOutAndMadeAgainStartsAfresh() = withScenes(scene("morning")) { p ->
    heldBack(p, 5 * minute)
    RemoteScenes.replace(p.context, JSONArray(), seven + 5 * minute)
    RemoteScenes.replace(p.context, JSONArray().put(scene("morning")), seven + 6 * minute)
    assertEquals(tomorrow, p.armed.last().second)
  }

  @Test fun aChangedSceneForgetsThatItWasHeldBack() = withScenes(scene("morning")) { p ->
    heldBack(p, 5 * minute)
    RemoteScenes.replace(p.context, JSONArray().put(scene("morning", schedule().put("hour", 9))), seven + 5 * minute)
    assertEquals(seven + 120 * minute, p.armed.last().second)
  }

  @Test fun anAlarmOfTheVersionBeforeRuns() = withScenes(scene("morning")) { p ->
    p.arrive("morning", null, seven + 5 * 60 * minute)
    assertEquals(listOf("morning"), p.ran)
  }

  /** It runs once, at its time by the new clock. */
  @Test fun withTheClockSetBackItWaitsForItsTimeAgain() = withScenes(scene("morning")) { p ->
    p.arrive("morning", seven, seven - 60 * minute)
    assertEquals(emptyList<String>(), p.ran)
    assertEquals(listOf(seven), p.armed.map { it.second })
  }

  @Test fun aSceneSwitchedOffOrGoneNeitherRunsNorArms() =
      withScenes(scene("off", schedule().put("enabled", false)), scene("other")) { p ->
        p.arrive("off", seven, seven)
        p.arrive("gone", seven, seven)
        assertEquals(emptyList<String>(), p.ran)
        assertEquals(emptyList<Any>(), p.armed)
      }

  @Test fun aSavedSceneWithoutAnIdDoesNotStopANewList() =
      withScenes(JSONObject().put("name", "No id"), scene("old")) { p ->
        RemoteScenes.replace(p.context, JSONArray().put(scene("new")))
        assertEquals(listOf("old"), p.cancelled)
        assertEquals(listOf("new"), p.armed.map { it.first })
        assertEquals("new", JSONObject(p.file.readText()).getJSONArray("scenes").getJSONObject(0).getString("id"))
      }
}
