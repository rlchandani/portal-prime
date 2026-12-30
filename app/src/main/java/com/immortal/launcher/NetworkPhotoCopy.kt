/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.util.Log
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * One photo from the network for a decoder that needs it from the start several times (size, picture, date). It is
 * read once: the first [open] passes the bytes on and writes them to a file on the way, each later one reads that file.
 * So a file that is no photo costs only its beginning, and no photo is ever whole in memory. Without room for the
 * file, each later [open] reads the photo from the network again.
 */
internal class NetworkPhotoCopy private constructor(
    private val source: InputStream,
    private val again: () -> InputStream?,
    private val copy: File,
    private val maxBytes: Long,
    private val tooLong: () -> Unit,
    create: (File) -> OutputStream,
) {
  /** Null once the copy can't be written or read. */
  private var written: OutputStream? = null
  private var opened = false
  private var total = 0L
  private var ended = false

  init {
    try {
      written = create(copy)
    } catch (e: IOException) {
      giveUpCopy(e)
    }
  }

  /** Null when the photo is longer than allowed. */
  private fun open(): InputStream? {
    if (!opened) {
      opened = true
      return Passing()
    }
    val buffer = ByteArray(CHUNK)
    while (!ended && written != null) take(buffer, 0, buffer.size)
    if (total > maxBytes) return null
    if (written != null) {
      try {
        return copy.inputStream()
      } catch (e: IOException) {
        giveUpCopy(e) // Android may clear the cache folder at any time.
      }
    }
    source.close()
    return again()
  }

  private fun take(buffer: ByteArray, offset: Int, length: Int): Int {
    if (ended) return -1
    PhotoSourceWork.checkpoint()
    val count = source.read(buffer, offset, length)
    val output = written
    if (count < 0) ended = true
    else if (output != null) {
      total += count
      if (total > maxBytes) {
        ended = true
        Log.w(TAG, "Home photo skipped: over ${maxBytes / (1024 * 1024)} MB")
        tooLong()
      } else {
        try {
          output.write(buffer, offset, count)
        } catch (e: IOException) {
          giveUpCopy(e)
        }
      }
    }
    return if (ended) -1 else count
  }

  /** The room it took is free again at once. */
  private fun giveUpCopy(why: IOException) {
    Log.w(TAG, "Home photo is read without a copy (${why.javaClass.simpleName})")
    close()
    copy.delete()
  }

  private fun close() {
    val output = written ?: return
    written = null
    try {
      output.close()
    } catch (e: IOException) {
      Log.w(TAG, "Home photo copy not closed (${e.javaClass.simpleName})")
    }
  }

  /** Closing it leaves the source open: the rest may still be wanted. */
  private inner class Passing : InputStream() {
    override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = take(buffer, offset, length)
  }

  companion object {
    /** Generous for a camera's own files. */
    const val MAX_BYTES = 64L * 1024 * 1024
    private const val CHUNK = 64 * 1024
    private const val TAG = "HomePhoto"
    private var active = 0 // guarded by this

    /**
     * Gives [decode] the photo to open as often as it likes; null when [source] has none. What [source] gives is
     * closed and [copy] deleted afterwards. [tooLong] is told of a photo over [maxBytes].
     */
    fun <T> of(
        source: () -> InputStream?, copy: File, maxBytes: Long = MAX_BYTES, tooLong: () -> Unit = {},
        create: (File) -> OutputStream = { it.outputStream() }, decode: (open: () -> InputStream?) -> T?,
    ): T? {
      synchronized(this) { active++ }
      try {
        return source()?.use { input ->
          val photo = NetworkPhotoCopy(input, source, copy, maxBytes, tooLong, create)
          try {
            decode(photo::open)
          } finally {
            photo.close()
          }
        }
      } finally {
        synchronized(this) {
          copy.delete()
          active--
        }
      }
    }

    /** Deletes a [copy] that a killed process left, unless this process is using it. */
    fun clearLeftover(copy: File) {
      synchronized(this) { if (active == 0) copy.delete() }
    }
  }
}
