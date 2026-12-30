/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import com.immortal.launcher.youtube.YtKeystoreSecureStore
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Household switches for Who's there? on this Portal (no biometric data here). */
internal data class WhosThereSettings(
    val enabled: Boolean = false,
    val pausedUntilMs: Long = 0L,
    val hidePrivateNear: Boolean = true,
    val consentAtMs: Long = 0L,
)

/**
 * Persistence for Who's there?. Templates and the people list live in ONE AES-256-GCM file
 * under a non-exportable Keystore key, in `noBackupFilesDir` (never backed up, never synced).
 * Switches are plain prefs; the audit is a plain counts-and-times file. All disk work runs on
 * one IO thread; readers get immutable snapshots from the [StateFlow]s.
 */
internal object WhosThereStore {
  private const val TAG = "HearthpaneWhosThere"
  private const val PREFS = "hearthpane_whos_there"
  private const val ALIAS = "hearthpane.whosthere.household"
  internal const val DIR = "whos_there"

  private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "whos-there-io").apply { isDaemon = true } }
  private val people = WhosTherePeople(io)
  private val settings = MutableStateFlow(WhosThereSettings())
  private val audit = MutableStateFlow<List<AuditEvent>>(emptyList())
  private val loadedFlow = MutableStateFlow(false)
  @Volatile private var app: Context? = null

  val householdState: StateFlow<WhosThereHousehold> = people.state
  val settingsState: StateFlow<WhosThereSettings> = settings.asStateFlow()
  val auditState: StateFlow<List<AuditEvent>> = audit.asStateFlow()
  val loaded: StateFlow<Boolean> = loadedFlow.asStateFlow()

  /** The names set up here; null while they aren't read yet or couldn't be, which is not the same as nobody. */
  fun knownNames(): List<String>? =
      if (loadedFlow.value && mutableLoadProblem.value == null) householdState.value.people.map { it.name } else null

  fun init(context: Context) {
    if (app != null) return
    app = context.applicationContext
    io.execute { load(context.applicationContext) }
  }

  private fun dir(c: Context) = File(c.noBackupFilesDir, DIR)
  private const val HOUSEHOLD_FILE = "household.bin"
  private const val UNREADABLE_FILE = "household.unreadable.bin"
  private val mutableLoadProblem = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
  /** Non-null when the saved people couldn't be read at start-up (shown in Settings › People). */
  val loadProblem: kotlinx.coroutines.flow.StateFlow<String?> = mutableLoadProblem

  private const val READ_TRIES = 3
  private const val READ_PAUSE_MS = 500L
  private const val LOST = "Faces saved on this Portal couldn't be read, so nobody is set up right now. " +
      "Set people up again; recognition starts fresh."
  private const val NOT_NOW = "Faces saved on this Portal can't be read at the moment. They are still here. " +
      "Restart the Portal to try again."

  private fun secure(c: Context) = YtKeystoreSecureStore(File(dir(c), HOUSEHOLD_FILE), ALIAS,
      sharing = { listOf(File(dir(c), HOUSEHOLD_FILE), File(dir(c), UNREADABLE_FILE)) })
  private fun auditFile(c: Context) = File(dir(c), "audit.txt")

  private fun load(c: Context) {
    val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    settings.value = WhosThereSettings(p.getBoolean("enabled", false), p.getLong("paused_until", 0L),
        p.getBoolean("hide_private_near", true), p.getLong("consent_at", 0L))
    val saved = firstRead(c)
    if (saved != null) people.loaded(saved) else {
      Log.w(TAG, "household file out of reach; kept")
      mutableLoadProblem.value = NOT_NOW
      people.unread { readHousehold(c)?.also { if (mutableLoadProblem.value == NOT_NOW) mutableLoadProblem.value = null } }
    }
    audit.value = runCatching { auditFile(c).takeIf { it.isFile }?.readText()?.let(WhosThereAudit::decode) }
        .getOrNull().orEmpty().let { WhosThereAudit.prune(it, System.currentTimeMillis()) }
    loadedFlow.value = true
  }

  /** The Keystore may need a moment right after a start. On [io], where waiting stops nobody. */
  private fun firstRead(c: Context): WhosThereHousehold? {
    repeat(READ_TRIES) {
      readHousehold(c)?.let { return it }
      Thread.sleep(READ_PAUSE_MS)
    }
    return readHousehold(c)
  }

  /** Null when the file can't be read now but may be later. One that is lost is moved aside, and nobody is set up. */
  private fun readHousehold(c: Context): WhosThereHousehold? = when (val read = secure(c).readSealed()) {
    is SealedRead.Text -> runCatching { read.text?.let(WhosThereCodec::decode) }
        .onFailure { setAside(c, it.javaClass.simpleName) }.getOrNull() ?: WhosThereHousehold()
    SealedRead.Gone -> WhosThereHousehold().also { setAside(c, "key lost or file damaged") }
    SealedRead.Later -> null
  }

  /**
   * Moves the file aside instead of letting the next save overwrite it, and says so in Settings › People: an unreadable
   * file silently became "nobody set up" and was then destroyed (found 2026-12-04).
   */
  private fun setAside(c: Context, why: String) {
    Log.w(TAG, "household file unreadable; starting empty ($why)")
    val file = File(dir(c), HOUSEHOLD_FILE)
    if (file.isFile && !file.renameTo(File(dir(c), UNREADABLE_FILE))) Log.w(TAG, "could not move the unreadable file aside")
    mutableLoadProblem.value = LOST
  }

  fun updateSettings(c: Context, edit: (WhosThereSettings) -> WhosThereSettings) {
    val next = synchronized(this) { edit(settings.value).also { settings.value = it } }
    io.execute {
      c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
          .putBoolean("enabled", next.enabled).putLong("paused_until", next.pausedUntilMs)
          .putBoolean("hide_private_near", next.hidePrivateNear).putLong("consent_at", next.consentAtMs).apply()
    }
  }

  /** Applies [edit] and writes the encrypted file. [onSaved] runs on the IO thread with the result. */
  fun updateHousehold(c: Context, edit: (WhosThereHousehold) -> WhosThereHousehold, onSaved: (Boolean) -> Unit = {}) =
      people.update(faces(c.applicationContext), edit) { ok -> if (ok && people.state.value.people.isEmpty()) mutableLoadProblem.value = null; onSaved(ok) }

  /** Deletes a person and their face templates. [onDone] runs on the IO thread; on false they are still on the page. */
  fun deletePerson(c: Context, id: String, onDone: (Boolean) -> Unit) =
      people.delete(faces(c.applicationContext), id) { ok ->
        if (ok) mutableLoadProblem.value = null // the unreadable file is gone too
        onDone(ok)
      }

  fun record(c: Context, kind: AuditKind, faces: Int = 0) {
    val now = System.currentTimeMillis()
    val next = synchronized(this) { WhosThereAudit.add(audit.value, AuditEvent(now, kind, faces), now).also { audit.value = it } }
    io.execute {
      runCatching {
        val f = auditFile(c.applicationContext)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(WhosThereAudit.encode(next))
        if (!tmp.renameTo(f)) tmp.delete()
      }.onFailure { Log.w(TAG, "audit save failed (${it.javaClass.simpleName})") }
    }
  }

  /** "Delete all recognition data on this Portal": people, templates, the key, and the audit. */
  fun deleteAll(c: Context, onDone: (Boolean) -> Unit = {}) {
    synchronized(this) { audit.value = emptyList() }
    updateSettings(c) { it.copy(enabled = false, pausedUntilMs = 0L, consentAtMs = 0L) }
    people.deleteAll {
      // Read back: a file that couldn't be deleted would bring the faces back at the next start.
      val gone = runCatching {
        val app = c.applicationContext
        val audit = auditFile(app)
        audit.delete()
        mutableLoadProblem.value = null
        faces(app).wipe() && !audit.exists()
      }.onFailure { Log.w(TAG, "recognition data not deleted (${it.javaClass.simpleName})") }.getOrDefault(false)
      onDone(gone)
    }
  }

  private fun faces(c: Context) = WhosThereFaceFiles(secure(c), File(dir(c), UNREADABLE_FILE)) {
    runCatching { SealingKeys.android.forget(ALIAS) }
        .onFailure { Log.w(TAG, "face key not deleted (${it.javaClass.simpleName})") }
  }
}
