/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.memory

import android.content.Context
import android.util.Log
import com.immortal.launcher.SavedRows
import com.immortal.launcher.SealedRead
import com.immortal.launcher.readSealed
import com.immortal.launcher.youtube.YtKeystoreSecureStore
import com.immortal.launcher.youtube.YtSecureStore
import com.immortal.launcher.youtube.deleteOrThrow
import com.immortal.launcher.youtube.replaceWith
import java.io.File
import java.io.IOException

/**
 * Personalization profiles at rest: one file per scope, `no_backup/memory/<scope>.bin`, each sealed
 * with AES-256-GCM under the non-exportable Keystore alias [ALIAS] (plan §3.2).
 *
 * - `no_backup`: never in Android backup. It is also not among the sealed settings backup's data
 *   files ([com.immortal.launcher.FleetBackupArchive.DATA_FILES], owner decision D10: memory is
 *   rebuildable), and [com.immortal.launcher.FleetSecretPaths] blocks it from every fleet file route.
 * - A file that is lost for good (key lost, corrupt, another scope's file) loads as an empty profile and is
 *   left in place until the next save or Forget; nothing here throws to the caller.
 * - One that only can't be read now loads as null. [MemoryRuntime] then saves nothing over it before it was read.
 * - Nothing is logged but scope tokens and exception classes; profile content never is.
 *
 * Slice 0: load/save/forget only. No writer calls [save] yet; debouncing is the slice 1 writer's job.
 */
internal class MemoryProfileStore(
    private val dir: File,
    private val secureFor: (File) -> YtSecureStore,
    private val log: (String) -> Unit,
) {
  /** The profile for [scope]; empty when there is none or it is lost, null when it can't be read now. */
  @Synchronized
  fun load(scope: MemoryScope): MemoryProfile? {
    val text = when (val read = secure(scope).readSealed()) {
      is SealedRead.Text -> read.text ?: return MemoryProfile(scope)
      SealedRead.Gone -> {
        log("memory ${scope.token}: lost; starting empty")
        return MemoryProfile(scope)
      }
      SealedRead.Later -> {
        log("memory ${scope.token}: can't be read now; kept")
        return null
      }
    }
    return try {
      MemoryProfileCodec.decode(text, scope)
    } catch (e: MemoryProfileCodec.FormatException) {
      log("memory ${scope.token}: bad format; starting empty")
      MemoryProfile(scope)
    }
  }

  /** Seals and writes [profile] (normalized). False when storage failed; the old file is then untouched. */
  @Synchronized
  fun save(profile: MemoryProfile): Boolean = try {
    secure(profile.scope).save(MemoryProfileCodec.encode(profile))
    true
  } catch (e: Exception) {
    log("memory ${profile.scope.token}: not saved (${e.javaClass.simpleName})")
    false
  }

  /** Deletes [scope]'s profile. True when nothing of it remains. */
  @Synchronized
  fun forget(scope: MemoryScope): Boolean {
    runCatching { secure(scope).clear() }
    return !file(scope).exists()
  }

  /**
   * Forget all: every scope's profile, plus any stray file in the directory, except the files in [keep] (names without
   * [SUFFIX]) and the two of [REMOVALS]. True when nothing else is left.
   */
  @Synchronized
  fun forgetAll(keep: Set<String> = emptySet()): Boolean {
    val kept = keep.map { it + SUFFIX } + REMOVALS + REMOVALS_COPY
    fun rest() = dir.listFiles().orEmpty().filter { it.name !in kept }
    rest().forEach { it.delete() }
    return rest().isEmpty()
  }

  /**
   * What is still to be forgotten; nothing when there is no such file, null when it can't be read. Lost, something
   * forgotten would be known again: a damaged one is made good by its copy, or by what can still be read of both.
   */
  fun loadRemovals(): MemoryRemovals? {
    if (!File(dir, REMOVALS).exists()) return MemoryRemovals()
    val first = readRemovals(REMOVALS)
    if (first?.damaged == false) return first.rows.single()
    val copy = readRemovals(REMOVALS_COPY)
    val whole = copy?.damaged == false
    if (first == null && !whole) return null
    log(if (whole) "memory removals: read from the copy" else "memory removals: damaged; what can be read of them counts")
    // The copy is written last, so the first one can say more. What either spares of a "Forget all" is spared.
    val found = copy?.rows.orEmpty() + first?.rows.orEmpty()
    return found.fold(MemoryRemovals()) { all, some -> all + some }
        .copy(wiped = found.mapNotNull { it.wiped }.reduceOrNull { all, some -> all + some })
  }

  /** Null when [name] isn't there or can't be read now. */
  private fun readRemovals(name: String): SavedRows.Read<MemoryRemovals>? = try {
    File(dir, name).takeIf { it.exists() }?.let { MemoryRemovals.read(it.readText()) }
  } catch (e: IOException) {
    log("memory removals: $name can't be read now; kept (${e.javaClass.simpleName})")
    null
  }

  /** Stores [removals] in the clear: it must work while the Keystore doesn't. False when that failed. */
  fun saveRemovals(removals: MemoryRemovals): Boolean = try {
    val bytes = removals.encode().toByteArray(Charsets.UTF_8)
    // The first one first: without it the copy doesn't count.
    listOf(REMOVALS, REMOVALS_COPY).map { File(dir, it) }
        .forEach { if (removals.isEmpty) it.deleteOrThrow() else it.replaceWith(bytes) }
    true
  } catch (e: IOException) {
    log("memory removals: not saved (${e.javaClass.simpleName})")
    false
  }

  /** The scopes that have a profile on disk. */
  @Synchronized
  fun scopes(): List<MemoryScope> = dir.listFiles().orEmpty()
      .filter { it.isFile && it.name.endsWith(SUFFIX) }
      .mapNotNull { MemoryScope.fromToken(it.name.removeSuffix(SUFFIX)) }
      .sortedBy { it.token }

  private fun file(scope: MemoryScope) = File(dir, scope.token + SUFFIX)

  private fun secure(scope: MemoryScope) = secureFor(file(scope))

  companion object {
    const val DIR = "memory"
    const val ALIAS = "hearthpane.memory"
    const val SUFFIX = ".bin"
    /** [MemoryRemovals], the one file here that isn't sealed. */
    const val REMOVALS = "removals.json"
    const val REMOVALS_COPY = "$REMOVALS.copy"
    private const val TAG = "HearthpaneMemory"

    @Volatile private var instance: MemoryProfileStore? = null

    fun get(context: Context): MemoryProfileStore = instance ?: synchronized(this) {
      instance ?: File(context.applicationContext.noBackupFilesDir, DIR).let { dir ->
        MemoryProfileStore(dir, { file -> sealedFile(dir, file.name) }, { Log.i(TAG, it) })
      }.also { instance = it }
    }

    /** One file in [dir]. All of them (profiles, usage counts, chip feedback) share one key. */
    fun sealedFile(dir: File, name: String): YtSecureStore =
        YtKeystoreSecureStore(File(dir, name), ALIAS, sharing = {
          dir.listFiles().orEmpty().filterNot { it.name.startsWith(REMOVALS) }
        })
  }
}
