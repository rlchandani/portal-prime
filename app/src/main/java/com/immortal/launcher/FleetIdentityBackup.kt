/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject

/** What remote management needs to keep working: the bearer token and whether the agent runs. */
internal data class FleetIdentity(val token: String, val enabled: Boolean)

/**
 * A second app-private copy of the [FleetIdentity]. If the preferences file is damaged Android loads it as empty, and
 * [FleetConfig] would then create a token nobody knows and leave the agent off, so the owner could only get back in
 * over USB. The copy lives outside backups ([android.content.Context.getNoBackupFilesDir]) and is only read when the
 * preferences hold no token.
 */
internal class FleetIdentityBackup(private val file: File?) {
  private var last: FleetIdentity? = null

  @Synchronized
  fun load(): FleetIdentity? = runCatching {
    val json = JSONObject(file?.readText() ?: return@runCatching null)
    FleetIdentity(json.getString("token"), json.getBoolean("enabled")).takeIf { it.token.isNotBlank() }
  }.getOrNull().also { last = it }

  /** Replace the copy whole, so a crash leaves the old or the new one. True when [identity] is the saved one. */
  @Synchronized
  fun save(identity: FleetIdentity): Boolean {
    val target = file ?: return true
    if (identity == last) return true
    val temporary = File(target.path + ".tmp")
    val saved = runCatching {
      target.parentFile?.mkdirs()
      FileOutputStream(temporary).use {
        it.write(JSONObject().put("token", identity.token).put("enabled", identity.enabled).toString().toByteArray())
        it.fd.sync()
      }
      temporary.renameTo(target)
    }.getOrDefault(false)
    if (saved) last = identity else temporary.delete()
    return saved
  }

  companion object {
    fun toRestore(storedToken: String?, saved: FleetIdentity?): FleetIdentity? =
        if (storedToken.isNullOrBlank()) saved else null
  }
}
