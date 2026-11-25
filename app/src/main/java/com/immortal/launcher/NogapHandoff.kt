/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.Executors

/**
 * The thin Android home for the *zero-gap* wake handoff file. All the buffer logic lives in the JVM-tested
 * [com.immortal.launcher.jarvis.wake.NogapBuffer] / [com.immortal.launcher.jarvis.wake.NogapPlan]; this object only
 * does the cross-app I/O: it writes the captured command audio to a single-slot file in Hearthpane's own external
 * dir (`files/nogap/handoff.pcm`) and exposes it to Jarvis's float card as a `content://` Uri with a per-launch read
 * grant (see [EXTRA_WAKE_PCM] and the FileProvider in the manifest).
 *
 * Cross-app on Android 10, Jarvis (a different signing key) cannot read Hearthpane's private files and
 * MODE_WORLD_READABLE is dead; a FileProvider grant is the robust, permission-free transfer. The file holds only the
 * command audio — no transcripts, no ids — is overwritten on every wake, deleted a few seconds after the handoff, and
 * gone on uninstall. Every file call is guarded so a bad write can never crash the capture thread.
 */
internal object NogapHandoff {
  private const val TAG = "HearthpaneWake"
  private const val DIR = "nogap"
  private const val FILE = "handoff.pcm"
  private const val AUTHORITY_SUFFIX = ".wake-handoff"
  private const val IO_THREAD = "nogap-handoff-io"

  /** Jarvis's float intent extra: the content Uri string of the captured pre-roll + command PCM (raw 16 kHz mono). */
  const val EXTRA_WAKE_PCM = "com.portal.assistant.float.extra.WAKE_PCM"

  /**
   * A single serial worker for every mutation of the one handoff file. Keeping the stale-file delete off the main
   * (launch-critical) thread AND the per-wake write off the capture (audio) thread both run here, and because it is
   * one FIFO thread the two can never race: the pre-launch delete is queued (at [deleteAsync] from the open path)
   * strictly before the fresh buffer is queued (at [write] from the end of the bridge), so the delete always finishes
   * first and never wipes the buffer we are about to hand off; the post-handoff cleanup delete, queued later still,
   * always runs after that write. Daemon so it never holds up process exit.
   */
  private val io = Executors.newSingleThreadExecutor { Thread(it, IO_THREAD).apply { isDaemon = true } }

  private fun dir(context: Context): File? =
      runCatching { File(context.getExternalFilesDir(null), DIR) }.getOrNull()

  private fun file(context: Context): File? = dir(context)?.let { File(it, FILE) }

  /** The fixed content Uri for the single-slot handoff file, or null when external storage is unavailable. */
  fun uri(context: Context): Uri? {
    val f = file(context) ?: return null
    return runCatching {
      FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, f)
    }.getOrNull()
  }

  /**
   * Capture thread: queue an overwrite of the single-slot file with [pcm] onto the serial [io] worker, so the audio
   * thread never blocks on storage and the write stays ordered behind any already-queued stale-file delete.
   */
  fun write(context: Context, pcm: ByteArray) {
    if (pcm.isEmpty()) return
    io.execute { writeNow(context, pcm) }
  }

  private fun writeNow(context: Context, pcm: ByteArray) {
    runCatching {
      val d = dir(context) ?: return
      if (!d.exists()) d.mkdirs()
      File(d, FILE).writeBytes(pcm)
      Log.i(TAG, "nogap: wrote ${pcm.size}-byte handoff buffer")
    }.onFailure { Log.w(TAG, "nogap: could not write the handoff buffer") }
  }

  /**
   * Queue a best-effort delete of the single-slot file onto the serial [io] worker: called before a fresh wake (off
   * the launch-critical main thread) and a few seconds after the handoff. Ordering behind any later [write] is
   * guaranteed by the single FIFO worker, so this never deletes a buffer still to be handed off.
   */
  fun deleteAsync(context: Context) {
    io.execute { runCatching { file(context)?.delete() } }
  }
}
