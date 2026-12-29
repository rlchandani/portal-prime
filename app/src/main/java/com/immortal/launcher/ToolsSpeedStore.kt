/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONException
import org.json.JSONObject

/** One finished speed test: its numbers and when it ended. Never an address, provider, server or network. */
internal data class SavedSpeedTest(val values: SpeedTestValues, val atMillis: Long) {
  companion object {
    /** Null unless every measurement finished, so a failed or stopped test never replaces a good one. */
    fun ofFinished(values: SpeedTestValues, missingMask: Int, atMillis: Long): SavedSpeedTest? =
        if (missingMask or SpeedTestPresentation.effectiveMissingMask(emptySet(), values) != 0) null
        else SavedSpeedTest(values, atMillis)
  }
}

internal object SavedSpeedTestCodec {
  private const val VERSION = 1
  /** The end of the year 9999: anything later is damage, not a wrong clock. */
  private const val LAST_MILLIS = 253_402_300_799_999L

  fun encode(saved: SavedSpeedTest): String = JSONObject()
      .put("v", VERSION).put("at", saved.atMillis)
      .put("pingMs", saved.values.pingMs).put("jitterMs", saved.values.jitterMs)
      .put("downMbps", saved.values.downMbps).put("upMbps", saved.values.upMbps)
      .toString()

  /** Null for anything but a whole, possible result; the repository reports it. */
  fun decode(text: String): SavedSpeedTest? = try {
    val json = JSONObject(text)
    val at = json.getLong("at")
    val values = SpeedTestValues(json.getDouble("pingMs"), json.getDouble("jitterMs"),
        json.getDouble("downMbps"), json.getDouble("upMbps"))
    if (json.getInt("v") != VERSION || at !in 1..LAST_MILLIS) null else SavedSpeedTest.ofFinished(values, 0, at)
  } catch (_: JSONException) {
    null
  }
}

/**
 * The last good result in memory, backed by one small file. [record] and [peek] never touch the
 * disk on the caller's thread; [current] may read it once, so call it off the main thread.
 */
internal class ToolsSpeedRepository(
    private val file: () -> File,
    private val writer: Executor,
    private val warn: (String) -> Unit,
) {
  private data class Held(val result: SavedSpeedTest?)

  /** Null until the file was read or a test finished. */
  private val memory = AtomicReference<Held?>(null)

  fun peek(): SavedSpeedTest? = memory.get()?.result

  fun current(): SavedSpeedTest? {
    // A test that finished during this read is newer than the file and stays.
    if (memory.get() == null) memory.compareAndSet(null, Held(read()))
    return peek()
  }

  fun record(result: SavedSpeedTest) {
    memory.set(Held(result))
    writer.execute { write(result) }
  }

  private fun read(): SavedSpeedTest? = try {
    val saved = file()
    when {
      !saved.exists() -> null
      saved.length() > MAX_BYTES -> null.also { warn("saved speed test is too large; ignored") }
      else -> SavedSpeedTestCodec.decode(saved.readText())
          ?: null.also { warn("saved speed test is damaged; ignored") }
    }
  } catch (failure: IOException) {
    null.also { warn("saved speed test unreadable (${failure.javaClass.simpleName})") }
  } catch (failure: SecurityException) {
    null.also { warn("saved speed test unreadable (${failure.javaClass.simpleName})") }
  }

  /** A whole new file takes the old one's place, or the old one stays. */
  private fun write(result: SavedSpeedTest) {
    try {
      val target = file()
      val temporary = File(target.parentFile, "${target.name}.tmp")
      FileOutputStream(temporary).use { output ->
        output.write(SavedSpeedTestCodec.encode(result).toByteArray(Charsets.UTF_8))
        output.fd.sync()
      }
      if (!temporary.renameTo(target)) throw IOException("rename failed")
    } catch (failure: IOException) {
      warn("speed test not saved (${failure.javaClass.simpleName})")
    } catch (failure: SecurityException) {
      warn("speed test not saved (${failure.javaClass.simpleName})")
    }
  }

  private companion object { const val MAX_BYTES = 4_096L }
}

/** This Portal's own last speed test. Kept out of backups: it says nothing about another device. */
internal object ToolsSpeedStore {
  private const val TAG = "HearthpaneSpeed"
  private const val FILE = "last-speed-test.json"
  private val writer = Executors.newSingleThreadExecutor { task ->
    Thread(task, "hearthpane-speed-io").apply { isDaemon = true }
  }
  @Volatile private var repository: ToolsSpeedRepository? = null

  fun of(context: Context): ToolsSpeedRepository = repository ?: synchronized(this) {
    repository ?: context.applicationContext.let { app ->
      ToolsSpeedRepository({ File(app.noBackupFilesDir, FILE) }, writer, { Log.w(TAG, it) })
    }.also { repository = it }
  }
}

/** The day a kept result is from, in the words the rest of the app uses. */
internal sealed class SpeedTestDay {
  object Today : SpeedTestDay()
  object Yesterday : SpeedTestDay()
  data class On(val date: String) : SpeedTestDay()
  /** The clock was wrong then or is wrong now, so any date would be invented. */
  object Unknown : SpeedTestDay()

  companion object {
    private const val DAY_MS = 86_400_000L
    /** 1 January 2026 UTC, before this was built: an earlier time is an unset clock. */
    private const val EARLIEST_MILLIS = 1_767_225_600_000L

    fun of(atMillis: Long, nowMillis: Long, zone: TimeZone = TimeZone.getDefault()): SpeedTestDay {
      val days = dayIndex(nowMillis, zone) - dayIndex(atMillis, zone)
      return when {
        atMillis < EARLIEST_MILLIS || days < 0 -> Unknown
        days == 0L -> Today
        days == 1L -> Yesterday
        year(atMillis, zone) == year(nowMillis, zone) -> On(CcDateFormats.format("MMM d", atMillis, zone))
        else -> On(CcDateFormats.format("MMM d, yyyy", atMillis, zone))
      }
    }

    private fun dayIndex(ms: Long, zone: TimeZone): Long = Math.floorDiv(ms + zone.getOffset(ms), DAY_MS)

    private fun year(ms: Long, zone: TimeZone): Int =
        Calendar.getInstance(zone).apply { timeInMillis = ms }.get(Calendar.YEAR)
  }
}
