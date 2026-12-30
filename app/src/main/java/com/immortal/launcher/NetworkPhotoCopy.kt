/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.util.Log
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * One photo from the network for a decoder that needs it from the start several times (size, picture, date). It is
 * read once: the first [open] passes the bytes on and writes them to a file on the way, each later one reads that file.
 * So a file that is no photo costs only its beginning, and no photo is ever whole in memory.
 */
internal class NetworkPhotoCopy private constructor(
    private val source: InputStream,
    private val copy: File,
    private val written: OutputStream,
    private val maxBytes: Long,
) {
  private var opened = false
  private var total = 0L
  private var ended = false
  private var tooLong = false

  /** Null when the photo is longer than allowed. */
  private fun open(): InputStream? {
    if (!opened) {
      opened = true
      return Passing()
    }
    val buffer = ByteArray(CHUNK)
    while (!ended) take(buffer, 0, buffer.size)
    if (!tooLong) return copy.inputStream()
    Log.w(TAG, "Home photo skipped: over ${maxBytes / (1024 * 1024)} MB")
    return null
  }

  private fun take(buffer: ByteArray, offset: Int, length: Int): Int {
    if (ended) return -1
    PhotoSourceWork.checkpoint()
    val count = source.read(buffer, offset, length)
    total += count.coerceAtLeast(0)
    tooLong = total > maxBytes
    ended = count < 0 || tooLong
    if (ended) return -1
    written.write(buffer, offset, count)
    return count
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

    /** Gives [decode] the photo to open as often as it likes. [source] is closed and [copy] deleted afterwards. */
    fun <T> of(source: InputStream, copy: File, maxBytes: Long = MAX_BYTES, decode: (open: () -> InputStream?) -> T): T =
        try {
          source.use { input ->
            copy.outputStream().use { output -> decode(NetworkPhotoCopy(input, copy, output, maxBytes)::open) }
          }
        } finally {
          copy.delete()
        }
  }
}
