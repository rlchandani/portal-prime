/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What each Store install is doing. Pure; [C] is the installer's confirm prompt (an Intent on a Portal). */
internal data class StoreInstallState<C>(
    /** Package to the line its card shows. */
    val status: Map<String, String> = emptyMap(),
    /** Installs Android is waiting for someone to confirm, kept until it reports how they ended. */
    val confirms: Map<String, Confirm<C>> = emptyMap(),
    /** Packages installed since the process started, counted so a repeat install is noticed too. */
    val installed: Map<String, Int> = emptyMap(),
    val nextConfirm: Long = 1L,
) {
  data class Confirm<C>(val id: Long, val prompt: C)

  fun progress(pkg: String, message: String): StoreInstallState<C> =
      if (message == INSTALLED) succeeded(pkg) else copy(status = status + (pkg to message))

  /** Android wants a tap. Without a [prompt] to show, only the status changes. */
  fun needsConfirm(pkg: String, prompt: C?): StoreInstallState<C> = copy(
      status = status + (pkg to CONFIRM),
      confirms = if (prompt == null) confirms - pkg else confirms + (pkg to Confirm(nextConfirm, prompt)),
      nextConfirm = nextConfirm + 1)

  fun succeeded(pkg: String): StoreInstallState<C> = copy(status = status + (pkg to INSTALLED), confirms = confirms - pkg,
      installed = installed + (pkg to (installed[pkg] ?: 0) + 1))

  fun ended(pkg: String, message: String): StoreInstallState<C> =
      copy(status = status + (pkg to message), confirms = confirms - pkg)

  /** The Store closed: results it showed are done with; installs still running (or waiting for a tap) stay. */
  fun closed(): StoreInstallState<C> = copy(status = status.filter { (pkg, s) ->
    if (s == CONFIRM) pkg in confirms else busy(s)
  })

  companion object {
    const val RESOLVING = "Resolving…"
    const val DOWNLOADING = "Downloading…"
    const val INSTALLING = "Installing…"
    const val CONFIRM = "Confirm to install…"
    const val INSTALLED = "Installed ✓"

    fun busy(status: String?): Boolean = status == RESOLVING || status == DOWNLOADING || status == INSTALLING || status == CONFIRM
  }
}

/**
 * Store installs, owned by the process: the download and the installer outlive the Store screen, but their status and
 * the installer's confirm prompt used to live in it, so leaving mid-download lost both and the app never installed
 * (found 2026-12-05). A prompt that arrives with the Store closed is shown when it is next opened.
 */
internal object StoreInstalls {
  private const val TAG = "HearthpaneStore"
  // Ids start at the clock, so a Store screen restored after a process death never mistakes a new prompt for an old one.
  private val mutable = MutableStateFlow(StoreInstallState<Intent>(nextConfirm = System.currentTimeMillis()))
  val state: StateFlow<StoreInstallState<Intent>> = mutable.asStateFlow()
  private var listening = false

  /** Main thread. A package already on its way is left alone. */
  fun install(context: Context, app: CatalogApp) {
    val appContext = context.applicationContext
    if (StoreInstallState.busy(state.value.status[app.packageName]) || !StoreCatalog.isCompatible(app)) return
    listen(appContext)
    StoreCatalog.install(appContext, app) { pkg, message -> mutable.update { it.progress(pkg, message) } }
  }

  fun storeClosed() = mutable.update { it.closed() }

  /** Main thread. Registered once, for the life of the process. */
  fun listen(appContext: Context) {
    if (listening) return
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(c: Context, intent: Intent) = onResult(c, intent)
    }
    // Not exported on every API (found 2026-12-05): on the Portal's Android 10 any app could send this action
    // with its own EXTRA_INTENT and have us launch it. ContextCompat adds a signature permission below 33.
    ContextCompat.registerReceiver(appContext, receiver, IntentFilter(STORE_INSTALL_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    listening = true
  }

  private fun onResult(context: Context, intent: Intent) {
    val pkg = intent.getStringExtra(STORE_EXTRA_PKG) ?: return
    when (val result = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        val prompt = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
        val safe = prompt?.takeIf { InstallConfirmIntent.safe(it, context.packageName) }
        if (safe == null) Log.w(TAG, "install confirmation refused: no usable prompt")
        mutable.update { it.needsConfirm(pkg, safe) }
      }
      PackageInstaller.STATUS_SUCCESS -> mutable.update { it.succeeded(pkg) }
      PackageInstaller.STATUS_FAILURE_ABORTED -> mutable.update { it.ended(pkg, "Installation cancelled") }
      else -> mutable.update { it.ended(pkg, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
          ?.let { m -> "Install failed: $m" } ?: "Install failed (status=$result)") }
    }
  }
}
