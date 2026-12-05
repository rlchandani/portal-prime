/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Intent
import androidx.compose.ui.semantics.Role
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.immortal.launcher.ui.theme.PortalPrimeTheme
import java.io.File
import kotlin.concurrent.thread

/**
 * Handles "open this APK" (ACTION_VIEW of an .apk) so a user can install any APK
 * they downloaded — from Chrome, a file manager, anywhere — through Immortal.
 *
 * On the Gen-1 Portal the stock installer dialog is broken, so this becomes the
 * working installer for the whole device: it routes the APK through the silent
 * install daemon. On newer models it falls back to the system installer.
 */
class ApkInstallActivity : ComponentActivity() {

  @Volatile private var incomingApk: File? = null
  @Volatile private var installInProgress = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val src: Uri? = intent?.data
    if (src == null) {
      finish()
      return
    }

    // The APK copy + PackageManager parse + icon decode are disk/IPC I/O; running them in onCreate
    // before setContent blocked the main thread (the heaviest single chunk on this screen's open).
    // Show a "Preparing…" scrim immediately, then do that work off the main thread and recompose.
    setContent {
      PortalPrimeTheme(darkTheme = true) {
        var info by remember { mutableStateOf<ApkInfo?>(null) }
        LaunchedEffect(src) {
          val loaded = withContext(Dispatchers.IO) { loadApk(src) }
          if (loaded == null) finish() else info = loaded
        }
        val ready = info
        if (ready == null) {
          InstallPreparing(onCancel = { finish() })
        } else {
          InstallPrompt(
              label = ready.label,
              icon = ready.icon,
              onCancel = { finish() },
              onInstall = { setStatus -> doInstall(ready.apk, ready.pkg, setStatus) },
          )
        }
      }
    }
  }

  /** The APK name/icon/path for the prompt, parsed off the main thread. */
  private data class ApkInfo(val apk: File, val label: String, val icon: ImageBitmap?, val pkg: String)

  /** Blocking: copy the incoming APK to a path we own, then parse its label/icon. Call off the main
   * thread. Records [incomingApk] right after the copy so [onDestroy] cleans it up even if parsing fails. */
  private fun loadApk(src: Uri): ApkInfo? {
    // The sharing app's provider is read through an unstable client, so its update can't kill Home.
    val apk = UnstableProvider.withStream(contentResolver, src) { open -> IncomingApkSnapshot.copy(cacheDir, open) }
        ?: return null
    incomingApk = apk
    val info = packageManager.getPackageArchiveInfo(apk.absolutePath, 0)?.applicationInfo
    info?.sourceDir = apk.absolutePath
    info?.publicSourceDir = apk.absolutePath
    val label = info?.loadLabel(packageManager)?.toString() ?: "this app"
    val icon: ImageBitmap? =
        runCatching { info?.loadIcon(packageManager)?.toBitmap(144, 144)?.asImageBitmap() }
            .getOrNull()
    val pkg = info?.packageName ?: "incoming"
    return ApkInfo(apk, label, icon, pkg)
  }

  /** The session-status receiver (app context), dropped with this screen if no final status came. */
  private var statusReceiver: android.content.BroadcastReceiver? = null

  override fun onDestroy() {
    statusReceiver?.let { runCatching { applicationContext.unregisterReceiver(it) } }
    statusReceiver = null
    if (!installInProgress) releaseIncoming(incomingApk)
    super.onDestroy()
  }

  private fun releaseIncoming(apk: File?) {
    if (apk == null) return
    runCatching { apk.delete() }
    if (incomingApk === apk) incomingApk = null
  }

  private fun doInstall(apk: File, pkg: String, setStatus: (String) -> Unit) {
    when {
      InstallDaemon.installPaused(this) ->
          setStatus("Paused — connect to your computer and run the Hearthpane installer again")
      InstallDaemon.isAvailable(this) -> {
        setStatus("Installing…")
        installInProgress = true
        try {
          thread {
            try {
              val ok = InstallDaemon.install(this, apk, pkg)
              runOnUiThread { setStatus(if (ok) "Installed ✓" else "Install failed") }
            } finally {
              releaseIncoming(apk)
              installInProgress = false
            }
          }
        } catch (failure: Throwable) {
          releaseIncoming(apk)
          installInProgress = false
          throw failure
        }
      }
      else -> {
        // Newer models (and Gen-1 with the overlay fix): install the APK we already copied to
        // our cache via a PackageInstaller session — the same robust path the App Store uses.
        // The system shows its own confirm dialog (STATUS_PENDING_USER_ACTION) which the user
        // taps; the terminal result comes back on APK_INSTALL_ACTION. This replaces the old
        // re-delegation to com.android.packageinstaller via ACTION_VIEW, which failed whenever
        // the source URI wasn't one that installer could read ("Couldn't install on this device").
        setStatus("Installing…")
        // Off the main thread (found 2026-12-05): the commit copies the whole APK into the session, and a
        // 50–100 MB copy on the UI thread froze the screen for seconds. The session owns its copy once written.
        installInProgress = true
        thread {
          try {
            commitSessionInstall(apk, setStatus)
          } finally {
            releaseIncoming(apk)
            installInProgress = false
          }
        }
      }
    }
  }

  private fun commitSessionInstall(apk: File, setStatus: (String) -> Unit) {
    val app = applicationContext
    val receiver =
        object : android.content.BroadcastReceiver() {
          override fun onReceive(c: android.content.Context, intent: Intent) {
            when (intent.getIntExtra(
                android.content.pm.PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)) {
              android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm =
                    if (android.os.Build.VERSION.SDK_INT >= 33)
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { startActivity(confirm?.takeIf { InstallConfirmIntent.safe(it, packageName) }) }
                    .onFailure { setStatus("Couldn't open the installer") }
              }
              android.content.pm.PackageInstaller.STATUS_SUCCESS -> {
                runCatching { app.unregisterReceiver(this) }
                runOnUiThread { setStatus("Installed ✓"); finish() }
              }
              else -> {
                runCatching { app.unregisterReceiver(this) }
                runOnUiThread { setStatus("Install failed") }
              }
            }
          }
        }
    val filter = IntentFilter(APK_INSTALL_ACTION)
    // Not exported on every API (Android 10 had no flag); registered on the app context, the same one every
    // unregister below uses (it used to register on the Activity, so those unregisters silently failed).
    androidx.core.content.ContextCompat.registerReceiver(app, receiver, filter,
        androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    statusReceiver = receiver
    runCatching { PackageInstallSessions.commit(this, apk, APK_INSTALL_ACTION) }
        .onFailure {
          runCatching { app.unregisterReceiver(receiver) }
          runOnUiThread { setStatus("Couldn't install on this device") }
        }
  }

  private companion object {
    const val APK_INSTALL_ACTION = "com.immortal.launcher.APK_INSTALL_STATUS"
  }
}

@Composable
private fun InstallPreparing(onCancel: () -> Unit) {
  Box(
      contentAlignment = Alignment.Center,
      modifier = Modifier.fillMaxSize().background(Color(0xCC000000)).dismissScrim("Cancel") { onCancel() },
  ) {
    Text("Preparing…", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
  }
}

@Composable
private fun InstallPrompt(
    label: String,
    icon: ImageBitmap?,
    onCancel: () -> Unit,
    onInstall: ((String) -> Unit) -> Unit,
) {
  var status by remember { mutableStateOf<String?>(null) }
  Box(
      contentAlignment = Alignment.Center,
      modifier =
          Modifier.fillMaxSize()
              .background(Color(0xCC000000))
              .dismissScrim("Cancel") { onCancel() },
  ) {
    Surface(
        color = Color(0xFF1C1C1E),
        shape = RoundedCornerShape(28.dp),
        modifier =
            Modifier.padding(24.dp)
                .width(420.dp)
                .blockScrimTaps(),
    ) {
      Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          modifier = Modifier.padding(28.dp).fillMaxWidth(),
      ) {
        if (icon != null) {
          Image(
              bitmap = icon,
              contentDescription = null,
              modifier = Modifier.size(72.dp).clip(RoundedCornerShape(16.dp)),
          )
          Spacer(Modifier.size(14.dp))
        }
        Text("Install $label?", color = Color.White, fontSize = 20.sp, textAlign = TextAlign.Center)
        Text(
            "via Hearthpane",
            color = Color(0xFF8A8A8A),
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
        status?.let {
          Spacer(Modifier.size(12.dp))
          Text(it, color = Color(0xFF8AB4F8), fontSize = 15.sp, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.size(22.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
          Text(
              if (status?.contains("✓") == true || status?.startsWith("Paused") == true)
                  "Close"
              else "Cancel",
              color = Color(0xFF8AB4F8),
              fontSize = 18.sp,
              modifier = Modifier.clickable(role = Role.Button) { onCancel() }.padding(12.dp),
          )
          if (status == null) {
            Spacer(Modifier.size(8.dp))
            Text(
                "Install",
                color = Color(0xFF8AB4F8),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable(role = Role.Button) { onInstall { s -> status = s } }.padding(12.dp),
            )
          }
        }
      }
    }
  }
}
