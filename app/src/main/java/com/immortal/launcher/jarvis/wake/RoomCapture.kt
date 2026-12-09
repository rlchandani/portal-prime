/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import org.json.JSONObject

/**
 * Listen-only room recording for building and proving a real wake word (owner + household consent, 2026-12-08):
 * the exact capture the wake engines use (VOICE_RECOGNITION, 16 kHz mono 16-bit), written as hourly WAV files, only while
 * wake would be listening ([WakePolicy]), never opening Jarvis and never making a sound. Files stay on the device until
 * pulled to the owner's Mac over USB and deleted ([clear]). Capped so it can never fill the Portal ([RoomCaptureFiles]).
 * Started by fleet `wake_engine {"engine":"record"}`; stopped by any other engine choice.
 */
internal class RoomCapture(private val context: Context) {
  @Volatile private var running = false
  private var thread: Thread? = null
  @Volatile var active = false
    private set

  @SuppressLint("MissingPermission") // RECORD_AUDIO is checked by WakePolicy before this starts.
  fun start() {
    if (running) return
    running = true
    thread = Thread({ loop() }, "hearthpane-room-capture").apply { isDaemon = true; start() }
  }

  fun stop() {
    running = false
    thread?.interrupt()
    thread = null
  }

  @SuppressLint("MissingPermission")
  private fun loop() {
    val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val record = runCatching {
      AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
          AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK_BYTES * 4))
    }.getOrNull()
    if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
      Log.w(TAG, "room capture: mic unavailable"); record?.release(); running = false; return
    }
    val dir = RoomCaptureFiles.dir(context)
    val buf = ByteArray(CHUNK_BYTES)
    var file: WavChunk? = null
    try {
      record.startRecording()
      active = true
      Log.i(TAG, "room capture: recording to ${dir.absolutePath}")
      while (running) {
        val n = record.read(buf, 0, buf.size)
        if (n <= 0) continue
        val now = System.currentTimeMillis()
        if (file == null || file.ageMs(now) >= RoomCaptureFiles.FILE_MS) {
          file?.close()
          file = null
          if (!RoomCaptureFiles.hasRoom(dir)) { Log.w(TAG, "room capture: cap reached, waiting for a pull"); sleepQuietly(); continue }
          file = WavChunk(File(dir, RoomCaptureFiles.name(now)), now)
        }
        file.write(buf, n)
      }
    } catch (e: Exception) {
      Log.w(TAG, "room capture ended: ${e.javaClass.simpleName}")
    } finally {
      active = false
      runCatching { file?.close() }
      runCatching { record.stop() }
      record.release()
      Log.i(TAG, "room capture: stopped")
    }
  }

  private fun sleepQuietly() = runCatching { Thread.sleep(RoomCaptureFiles.CAP_RETRY_MS) }

  /** One WAV file: header written up front, sizes patched on close (and every write, so a kill leaves a valid file). */
  private class WavChunk(private val file: File, private val startedMs: Long) {
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0); write(RoomCaptureFiles.wavHeader(0)) }
    private var dataBytes = 0L
    fun ageMs(now: Long) = now - startedMs
    fun write(b: ByteArray, n: Int) {
      raf.seek(RoomCaptureFiles.HEADER_BYTES + dataBytes); raf.write(b, 0, n); dataBytes += n
      raf.seek(0); raf.write(RoomCaptureFiles.wavHeader(dataBytes))
    }
    fun close() = raf.close()
  }

  companion object {
    private const val TAG = "HearthpaneWake"
    const val SAMPLE_RATE = 16_000
    /** 0.5 s of 16 kHz mono 16-bit per read. */
    private const val CHUNK_BYTES = SAMPLE_RATE
  }
}

/** Naming, caps and the WAV header (pure, unit-tested), plus the fleet status/clear. */
internal object RoomCaptureFiles {
  const val HEADER_BYTES = 44
  const val FILE_MS = 60 * 60_000L
  /** Never more than this on the device (~52 h); leave at least [MIN_FREE_BYTES] free for the Portal. */
  const val CAP_BYTES = 6L * 1024 * 1024 * 1024
  const val MIN_FREE_BYTES = 3L * 1024 * 1024 * 1024
  const val CAP_RETRY_MS = 60_000L

  fun dir(context: Context): File =
      File(context.getExternalFilesDir(null) ?: context.filesDir, "room-capture").apply { mkdirs() }

  fun name(startMs: Long) = "room-$startMs.wav"

  fun used(dir: File): Long = dir.listFiles()?.filter { it.name.endsWith(".wav") }?.sumOf { it.length() } ?: 0L

  fun hasRoom(dir: File): Boolean = hasRoom(used(dir), dir.usableSpace)

  fun hasRoom(usedBytes: Long, freeBytes: Long): Boolean = usedBytes < CAP_BYTES && freeBytes > MIN_FREE_BYTES

  /** Canonical 44-byte PCM WAV header for 16 kHz mono 16-bit with [dataBytes] of samples. */
  fun wavHeader(dataBytes: Long): ByteArray {
    val b = java.nio.ByteBuffer.allocate(HEADER_BYTES).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()); b.putInt((36 + dataBytes).toInt()); b.put("WAVE".toByteArray())
    b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(RoomCapture.SAMPLE_RATE)
    b.putInt(RoomCapture.SAMPLE_RATE * 2); b.putShort(2); b.putShort(16)
    b.put("data".toByteArray()); b.putInt(dataBytes.toInt())
    return b.array()
  }

  fun status(context: Context): JSONObject {
    val d = dir(context)
    val files = d.listFiles()?.filter { it.name.endsWith(".wav") }.orEmpty()
    val bytes = files.sumOf { it.length() }
    return JSONObject().put("files", files.size).put("bytes", bytes)
        .put("hours", Math.round((bytes - files.size * HEADER_BYTES) / (RoomCapture.SAMPLE_RATE * 2.0) / 36.0) / 100.0)
        .put("path", d.absolutePath).put("freeBytes", d.usableSpace)
  }

  /** Delete pulled files: {"clear":true} all, or {"before":<ms>} files started before then. */
  fun apply(context: Context, body: JSONObject): JSONObject {
    val d = dir(context)
    val before = body.optLong("before", if (body.optBoolean("clear")) Long.MAX_VALUE else 0L)
    var deleted = 0
    if (before > 0) d.listFiles()?.filter { f ->
      f.name.endsWith(".wav") && (f.name.removePrefix("room-").removeSuffix(".wav").toLongOrNull() ?: 0L) < before
    }?.forEach { if (it.delete()) deleted++ }
    return status(context).put("deleted", deleted)
  }
}
