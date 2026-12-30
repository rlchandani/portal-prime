/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.AlarmManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What asked for a run: the background tick installs only when idle; the two manual ones don't wait. */
internal enum class OtaTrigger { SCHEDULED, CHECK, INSTALL }

/**
 * Hearthpane's wireless updater (GitHub Releases feed, [OtaConstants.FEED_URL]). Checks at start and
 * every [OtaConstants.CHECK_INTERVAL_MS]; installs automatically only when the wait set on this Portal
 * is over ([OtaReleaseWait], none by default) and [OtaIdlePolicy] allows.
 * Every install, manual or not, passes the manifest, size, SHA-256, package, version and pinned
 * signer checks first. Developer mode pauses it entirely unless a fleet operator forces a run, so
 * a pushed build is never overwritten. One run at a time on a private worker thread.
 */
internal object OtaUpdater {
  private const val TAG = "HearthpaneOta"
  private const val PREFS = "hearthpane_ota"
  private const val KEY_LAST_CHECK = "last_check_at"
  /** Written by older versions, which counted each release by itself and by the date. */
  private const val KEY_AVAILABLE_CODE = "available_code"
  private const val KEY_AVAILABLE_SINCE = "available_since"
  private const val KEY_PENDING_INSTALLED = "pending_installed_code"
  private const val KEY_PENDING_WAITED = "pending_waited_ms"
  private const val KEY_PENDING_COUNTED_AT = "pending_counted_at"
  private const val KEY_TIGHT_AT = "tight_at"
  /** Below the app's own files. */
  const val APK_DIR = "ota"
  const val APK_NAME = "hearthpane.apk"

  private val mutable = MutableStateFlow(OtaState())
  val state: StateFlow<OtaState> = mutable.asStateFlow()

  private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, TAG).apply { isDaemon = true } }
  private val running = AtomicBoolean(false)
  private val started = AtomicBoolean(false)
  private val main by lazy { Handler(Looper.getMainLooper()) }
  @Volatile private var lastFetchElapsedMs: Long? = null
  @Volatile private var lastFetchFailed = false
  /** A version whose install failed is retried automatically only after the next fetch. */
  @Volatile private var autoInstallBlockedFor: Long? = null
  /** The feed's newest release when GitHub said its APK is gone; passed over until the next fetch. */
  @Volatile private var missingLatest: Long? = null
  /** A version whose confirmation didn't go through is retried sooner, with backoff. */
  @Volatile private var confirmRetry: OtaConfirmRetry? = null
  /** Free space and broken downloads. A check doesn't clear it, unlike [autoInstallBlockedFor]. Worker thread only. */
  private var downloadGate: OtaDownloadGate? = null

  /** Arms the background tick once per process (called from [ImmortalApp]). */
  fun start(context: Context) {
    val app = context.applicationContext
    if (!started.compareAndSet(false, true)) return
    // Before any install can start in this process: drop sessions an earlier process left
    // pending (their result receiver is gone, so they could never finish or be cleaned up).
    HeadlessInstaller.abandonOrphanedSessions(app)
    refresh(app)
    scheduleTick(app, OtaConstants.STARTUP_DELAY_MS)
  }

  /** Re-reads installed version, developer mode and the persisted last-check time. */
  fun refresh(context: Context): OtaState {
    val installed = OtaDevice.installedVersion(context)
    val lastCheck = prefs(context).getLong(KEY_LAST_CHECK, 0L).takeIf { it > 0L }
    val wait = releaseWait(context, installed.code)
    val whatsNew = OtaWhatsNewStore.current(context, installed.code)
    mutable.update {
      it.copy(installedVersionCode = installed.code, installedVersionName = installed.name,
          devMode = DevMode.isEnabled(context), lastCheckAtMs = it.lastCheckAtMs ?: lastCheck,
          whatsNew = whatsNew, releaseWait = wait,
          waitingFor = if (it.busy) it.waitingFor else OtaReleaseWait.reason(it.waitingFor, wait))
    }
    return mutable.value
  }

  /** Null without a wait: then the release log isn't even opened. */
  private fun releaseWait(context: Context, installedVersionCode: Long): OtaReleaseWaitState? {
    val days = OtaWaitConfig.load(context).days
    if (days == OtaWaitConfig.NO_WAIT) return null
    return OtaReleaseWait.state(days, OtaReleaseStore.read(context, installedVersionCode))
  }

  /** Starts a run, or returns null when one is already in progress. */
  fun submit(context: Context, trigger: OtaTrigger, force: Boolean = false): Future<OtaState>? {
    val app = context.applicationContext
    if (!running.compareAndSet(false, true)) return null
    return runCatching {
      worker.submit(Callable {
        try {
          run(app, trigger, force)
        } catch (t: Throwable) {
          Log.w(TAG, "update run failed", t)
          fail(OtaError.INSTALL)
        } finally {
          running.set(false)
        }
      })
    }.onFailure { running.set(false) }.getOrNull()
  }

  /** [work] while no update can start. Null, and nothing done, while one runs or waits for its confirmation. */
  fun <T> whileIdle(context: Context, work: () -> T): T? {
    if (!running.compareAndSet(false, true)) return null
    return try {
      if (confirmRetry != null || context.packageManager.packageInstaller.mySessions.isNotEmpty()) null else work()
    } finally {
      running.set(false)
    }
  }

  private fun run(context: Context, trigger: OtaTrigger, force: Boolean): OtaState {
    refresh(context)
    if (DevMode.isEnabled(context) && !force) {
      Log.i(TAG, "developer mode on; update run skipped")
      return mutable.value
    }
    // Without the installed version every build would look newer; never guess.
    val installed = mutable.value.installedVersionCode
    if (installed <= 0L) return fail(OtaError.INSTALL)
    val waitDays = OtaWaitConfig.load(context).days
    val waits = waitDays != OtaWaitConfig.NO_WAIT
    if (waits) OtaReleaseStore.count(context, installed)
    // Manual runs always fetch; the 15-minute tick reuses the known manifest between fetches.
    val due = OtaSchedule.fetchDue(lastFetchElapsedMs, lastFetchFailed, SystemClock.elapsedRealtime())
    val manifest = (if (trigger != OtaTrigger.SCHEDULED || due) check(context) else mutable.value.available)
        ?: return mutable.value
    val log = if (waits) OtaReleaseStore.sighted(context, installed, manifest) else OtaReleaseLog()
    if (waits) refresh(context)
    if (trigger == OtaTrigger.CHECK) return mutable.value
    // "Update now" and a fleet install take the newest release at once.
    if (trigger == OtaTrigger.INSTALL) return installNow(context, manifest)
    return installWaited(context, waitDays, manifest, log)
  }

  private fun installNow(context: Context, manifest: OtaManifest): OtaState = try {
    install(context, manifest, manual = true)
  } catch (e: OtaGoneException) {
    Log.w(TAG, "download failed: ${e.message}")
    fail(OtaError.DOWNLOAD)
  }

  /** The automatic install: the newest release whose wait is over, or without a wait simply [latest]. */
  private fun installWaited(context: Context, days: Int, latest: OtaManifest, log: OtaReleaseLog): OtaState {
    val outcome = OtaReleaseRun.run(days, latest, log, missingLatest,
        gone = { missing, newestMissing ->
          Log.w(TAG, "${missing.versionName} (${missing.versionCode}) is gone from GitHub")
          // An older release that was taken back is no fault to show; the newest one missing is, and stays shown
          // (trying the older one has cleared it).
          if (newestMissing) fail(OtaError.DOWNLOAD)
          else mutable.update { it.copy(phase = OtaPhase.AVAILABLE, error = null) }
        },
        attempt = { installWhenIdle(context, it) })
    missingLatest = outcome.missingLatest
    if (outcome.log != log) {
      OtaReleaseStore.save(context, outcome.log)
      refresh(context)
    }
    if (outcome.waits) {
      mutable.update { it.copy(waitingFor = OtaReleaseWait.reason(null, OtaReleaseWait.state(days, outcome.log))) }
    }
    return mutable.value
  }

  private fun installWhenIdle(context: Context, choice: OtaChoice): OtaState {
    val manifest = choice.manifest
    if (autoInstallBlockedFor == manifest.versionCode) return mutable.value
    showSpace(gate(context).fits(manifest.size))
    if (gate(context).paused(manifest.versionCode)) return mutable.value
    if (!OtaRetryPolicy.due(confirmRetry, manifest.versionCode, SystemClock.elapsedRealtime())) return mutable.value
    val pendingForMs = choice.overdueMs ?: pendingFor(context)
    val wait = OtaIdlePolicy.waitReason(OtaDevice.signals(context, pendingForMs), manual = false)
    mutable.update { it.copy(waitingFor = wait) }
    if (wait != null) return mutable.value
    return install(context, manifest, manual = false)
  }

  /** Said as soon as it is known, not only once the Portal is idle; and taken back once there is room. */
  private fun showSpace(fits: Boolean) = mutable.update {
    when {
      !fits -> it.copy(phase = OtaPhase.FAILED, error = OtaError.NO_SPACE)
      it.error == OtaError.NO_SPACE -> it.copy(phase = OtaPhase.AVAILABLE, error = null)
      else -> it
    }
  }

  private fun gate(context: Context): OtaDownloadGate = downloadGate ?: OtaDownloadGate(
      freeBytes = { context.filesDir.usableSpace },
      elapsedMs = SystemClock::elapsedRealtime,
      wallMs = System::currentTimeMillis,
      loadTightAt = { prefs(context).getLong(KEY_TIGHT_AT, 0L).takeIf { it > 0L } },
      saveTightAt = { at ->
        val edit = prefs(context).edit()
        (if (at == null) edit.remove(KEY_TIGHT_AT) else edit.putLong(KEY_TIGHT_AT, at)).apply()
      },
  ).also { downloadGate = it }

  /** Fetches and validates the manifest; returns it only when a newer, valid build is published. */
  private fun check(context: Context): OtaManifest? {
    mutable.update { it.copy(phase = OtaPhase.CHECKING, error = null, waitingFor = null) }
    val installed = mutable.value.installedVersionCode
    val fetched = runCatching { OtaHttp.fetchManifest() }
        .onFailure { Log.w(TAG, "manifest fetch failed: ${it.javaClass.simpleName}") }
    lastFetchElapsedMs = SystemClock.elapsedRealtime()
    autoInstallBlockedFor = null
    missingLatest = null
    val checkedAt = System.currentTimeMillis()
    prefs(context).edit().putLong(KEY_LAST_CHECK, checkedAt).apply()
    val json = fetched.getOrNull()
    val result = json?.let { OtaManifestParser.parse(it, context.packageName, installed, Build.VERSION.SDK_INT) }
    lastFetchFailed = json == null ||
        (result as? OtaManifestResult.Rejected)?.reason?.let(OtaIntegrity::errorFor) != null
    return when (result) {
      null -> null.also { publish(OtaPhase.FAILED, null, OtaError.NETWORK, checkedAt) }
      is OtaManifestResult.Valid -> result.manifest.also {
        Log.i(TAG, "update available: ${it.versionName} (${it.versionCode}), installed $installed")
        publish(OtaPhase.AVAILABLE, it, null, checkedAt)
      }
      is OtaManifestResult.Rejected -> null.also {
        val error = OtaIntegrity.errorFor(result.reason)
        // Nothing waits any more: a release was withdrawn, or this is the newest.
        if (result.reason == OtaRejection.NOT_NEWER) prefs(context).edit().remove(KEY_PENDING_INSTALLED).apply()
        if (result.reason == OtaRejection.NOT_NEWER && OtaWaitConfig.load(context).days != OtaWaitConfig.NO_WAIT) {
          OtaReleaseStore.clear(context)
          mutable.update { it.copy(releaseWait = releaseWait(context, installed)) }
        }
        if (error != null) Log.w(TAG, "manifest rejected: ${result.reason}")
        publish(if (error == null) OtaPhase.UP_TO_DATE else OtaPhase.FAILED, null, error, checkedAt)
      }
    }
  }

  /** Throws [OtaGoneException] when the release was deleted; every other failure ends in the returned state. */
  private fun install(context: Context, manifest: OtaManifest, manual: Boolean): OtaState {
    if (InstallDaemon.installPaused(context)) return fail(OtaError.PAUSED)
    gate(context).refusal(manifest.size, manual)?.let {
      Log.w(TAG, "not downloaded: ${it.code}, needs ${OtaDownloadGate.neededBytes(manifest.size)} bytes")
      return fail(it)
    }
    mutable.update { it.copy(phase = OtaPhase.DOWNLOADING, error = null, waitingFor = null, installing = manifest,
        downloadPercent = null) }
    val apk = File(File(context.filesDir, APK_DIR), APK_NAME)
    try {
      val downloaded = try {
        OtaHttp.downloadApk(manifest, apk) { percent -> mutable.update { it.copy(downloadPercent = percent) } }
      } catch (e: OtaIntegrityException) {
        Log.w(TAG, "download rejected: ${e.message}")
        return blocked(manifest, OtaError.INTEGRITY)
      } catch (e: OtaGoneException) {
        throw e
      } catch (e: IOException) {
        Log.w(TAG, "download failed: ${e.javaClass.simpleName}")
        return fail(gate(context).failed(manifest.versionCode, manifest.size, manual))
      }
      gate(context).downloaded()
      OtaIntegrity.checkDownload(manifest, downloaded.bytes, downloaded.sha256)?.let { return blocked(manifest, it) }
      OtaIntegrity.checkArchive(manifest, OtaDevice.archiveFacts(context, apk))?.let { return blocked(manifest, it) }
      mutable.update { it.copy(phase = OtaPhase.INSTALLING) }
      Log.i(TAG, "installing ${manifest.versionName} (${manifest.versionCode})")
      OtaWhatsNewStore.installing(context, manifest)
      // On success Android replaces this process; reaching the lines below means it survived.
      val outcome = OtaDevice.install(context, apk)
      if (outcome.confirmationFailed) return confirmFailed(context, manifest, outcome)
      if (!outcome.ok) {
        Log.w(TAG, "install of ${manifest.versionName} failed: ${HeadlessInstallPolicy.describe(outcome)}")
        return blocked(manifest, OtaError.INSTALL)
      }
      confirmRetry = null
      refresh(context)
      mutable.update { it.copy(phase = OtaPhase.UP_TO_DATE, available = null, confirmFailures = 0, nextRetryAtMs = null) }
      return mutable.value
    } finally {
      if (apk.exists() && !apk.delete()) Log.w(TAG, "couldn't remove the downloaded APK")
    }
  }

  /** The dialog was never accepted: say so, and retry on a short backoff instead of waiting 6 h. */
  private fun confirmFailed(context: Context, manifest: OtaManifest, outcome: HeadlessInstallOutcome): OtaState {
    val now = SystemClock.elapsedRealtime()
    val retry = OtaRetryPolicy.afterFailure(confirmRetry, manifest.versionCode, now).also { confirmRetry = it }
    val delay = retry.nextAtElapsedMs - now
    Log.w(TAG, "install of ${manifest.versionName} not confirmed (failure ${retry.failures}): " +
        "${HeadlessInstallPolicy.describe(outcome)}; retrying in ${delay / 1000}s")
    scheduleRetry(context, delay)
    mutable.update {
      it.copy(phase = OtaPhase.FAILED, error = OtaError.CONFIRM_FAILED, confirmFailures = retry.failures,
          nextRetryAtMs = System.currentTimeMillis() + delay)
    }
    return mutable.value
  }

  private fun blocked(manifest: OtaManifest, error: OtaError): OtaState {
    autoInstallBlockedFor = manifest.versionCode
    return fail(error)
  }

  private fun fail(error: OtaError): OtaState {
    mutable.update { it.copy(phase = OtaPhase.FAILED, error = error) }
    return mutable.value
  }

  private fun publish(phase: OtaPhase, available: OtaManifest?, error: OtaError?, checkedAt: Long) {
    mutable.update { it.copy(phase = phase, available = available, error = error, lastCheckAtMs = checkedAt) }
  }

  /** How long an update has been waiting ([OtaPending]), remembered across restarts. */
  private fun pendingFor(context: Context): Long {
    val p = prefs(context)
    val saved = if (p.contains(KEY_PENDING_INSTALLED) && p.contains(KEY_PENDING_COUNTED_AT))
        OtaPending(p.getLong(KEY_PENDING_INSTALLED, 0L), p.getLong(KEY_PENDING_WAITED, 0L), p.getLong(KEY_PENDING_COUNTED_AT, 0L))
        else null
    val pending = OtaPending.at(saved, mutable.value.installedVersionCode, SystemClock.elapsedRealtime())
    p.edit().putLong(KEY_PENDING_INSTALLED, pending.installedCode).putLong(KEY_PENDING_WAITED, pending.waitedMs)
        .putLong(KEY_PENDING_COUNTED_AT, pending.countedAtMs).remove(KEY_AVAILABLE_CODE).remove(KEY_AVAILABLE_SINCE).apply()
    return pending.waitedMs
  }

  private fun scheduleTick(context: Context, delayMs: Long) {
    val alarms = context.getSystemService(AlarmManager::class.java)
    val at = SystemClock.elapsedRealtime() + delayMs
    val listener = AlarmManager.OnAlarmListener {
      submit(context, OtaTrigger.SCHEDULED)
      scheduleTick(context, OtaConstants.TICK_MS)
    }
    val armed = alarms != null && runCatching {
      alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, TAG, listener, main)
    }.onFailure { Log.w(TAG, "update alarm not armed", it) }.isSuccess
    // Without AlarmManager the process-lifetime handler still keeps the schedule.
    if (!armed) main.postDelayed({ listener.onAlarm() }, delayMs)
  }

  /** One extra scheduled run for a confirmation retry; the regular tick keeps its own cadence. */
  private fun scheduleRetry(context: Context, delayMs: Long) {
    val alarms = context.getSystemService(AlarmManager::class.java)
    val at = SystemClock.elapsedRealtime() + delayMs
    val listener = AlarmManager.OnAlarmListener { submit(context, OtaTrigger.SCHEDULED) }
    val armed = alarms != null && runCatching {
      alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, "$TAG:retry", listener, main)
    }.onFailure { Log.w(TAG, "retry alarm not armed", it) }.isSuccess
    if (!armed) main.postDelayed({ listener.onAlarm() }, delayMs)
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
