/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject

/**
 * A second private copy of the last known [WakeHere] value, outside backups, as
 * [com.immortal.launcher.FleetIdentityBackup] keeps the fleet identity. Android loads a damaged preference file as
 * empty without a word; this tells that apart from a Portal that never had a value. Null [file]: no private folder.
 */
internal class WakeHereCopy(private val file: File?) {
  sealed interface Saved {
    data object None : Saved
    data object Unreadable : Saved
    data class Known(val on: Boolean) : Saved
  }

  fun load(): Saved {
    val copy = file?.takeIf { it.exists() } ?: return Saved.None
    return runCatching<Saved> { Saved.Known(JSONObject(copy.readText()).getBoolean(KEY)) }.getOrDefault(Saved.Unreadable)
  }

  /** Replaces the copy whole, so a crash leaves the old or the new one. */
  fun save(on: Boolean): Boolean {
    val target = file ?: return true
    if (load() == Saved.Known(on)) return true
    val temporary = File(target.path + ".tmp")
    return runCatching {
      target.parentFile?.mkdirs()
      FileOutputStream(temporary).use { it.write(JSONObject().put(KEY, on).toString().toByteArray()); it.fd.sync() }
      temporary.renameTo(target)
    }.getOrDefault(false).also { if (!it) temporary.delete() }
  }

  companion object {
    private const val KEY = "on"

    fun of(context: Context) = WakeHereCopy(context.noBackupFilesDir?.let { File(it, "wake-here.json") })

    /** The preference file [name] on disk, or null when it isn't there (or there is no data folder: a JVM test). */
    fun prefsFile(context: Context, name: String): File? =
        context.dataDir?.let { File(it, "shared_prefs/$name.xml") }?.takeIf { it.exists() }

    /** A whole preference file, or none at all. A cut-off or unreadable one loads as empty. */
    fun intact(prefs: File?): Boolean {
      if (prefs == null) return true
      val text = runCatching { prefs.readText() }.getOrNull() ?: return false
      return "</map>" in text || Regex("<map\\s*/>").containsMatchIn(text)
    }
  }
}
