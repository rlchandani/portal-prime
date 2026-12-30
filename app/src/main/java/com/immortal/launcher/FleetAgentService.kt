/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The Fleet Agent: a foreground service that runs [FleetHttpServer]/[FleetRoutes]
 * so a laptop tool can deploy/update/configure this Portal over WiFi.
 *
 * Why this is the reboot-proof channel: adb-over-WiFi can't auto-survive a reboot
 * on these non-root Android 9/10 Portals (the TCP port is a root-only system
 * property), but an app foreground service
 * comes straight back. [ensureRunning] is called from [ImmortalApp.onCreate] and
 * [BootReceiver], the same hooks that re-assert ADB and the screensaver, so the
 * agent is reachable again after a power-cycle with no USB and no root.
 *
 * Off by default: [ensureRunning] no-ops until provisioning enables it, so an
 * un-provisioned device never opens a port.
 */
class FleetAgentService : Service() {

  private var server: FleetHttpServer? = null
  private var wifiLock: WifiManager.WifiLock? = null

  override fun onCreate() {
    super.onCreate()
    // A sticky restart can create us before the deferred startup steps register our routes.
    DeferredStartup.ensureStarted()
    createChannel()
    startForeground(NOTIF_ID, notification())
    acquireWifiLock()
    // So the agent can install apps headlessly (auto-confirm the installer dialog).
    SettingsGuard.enableInstallConfirm(applicationContext)
    val routes = FleetRoutes(applicationContext).also { it.refreshCatalog() }
    val port = FleetConfig.port(this)
    // start() keeps trying by itself while the port can't be opened.
    server =
        runCatching { FleetHttpServer(port) { req -> routes.handle(req) }.also { it.start() } }
            .onFailure { Log.w(TAG, "fleet server failed to start on :$port", it) }
            .getOrNull()
    // Advertise this Portal + browse for peers, so the phone remote can list other devices.
    // Off the main thread: NsdManager's first use waits for system_server's NSD service to
    // connect (~220 ms on a cold boot), and this callback runs right after Home's first frame.
    val app = applicationContext
    val name = FleetConfig.name(this)
    discovery.submitLogged("start") { RemoteDiscovery.start(app, name, port) }
  }

  private fun ExecutorService.submitLogged(what: String, block: () -> Unit) {
    runCatching { execute { runCatching(block).onFailure { Log.w(TAG, "remote discovery $what failed", it) } } }
        .onFailure { Log.w(TAG, "remote discovery $what not scheduled", it) }
  }

  /**
   * Keep WiFi at full power while the agent runs. Without this an idle, screen-off
   * Portal power-saves its radio and the laptop's first request can be dropped or
   * delayed — the device reads as briefly "offline." No permission required.
   */
  private fun acquireWifiLock() {
    runCatching {
      val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
      @Suppress("DEPRECATION") // FULL_HIGH_PERF is right for an always-reachable agent on API 28/29
      wifiLock =
          wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "immortal:fleet-agent")?.apply {
            setReferenceCounted(false)
            acquire()
          }
    }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    runCatching { server?.stop() }
    server = null
    discovery.submitLogged("stop") { RemoteDiscovery.stop() }
    runCatching { wifiLock?.release() }
    wifiLock = null
    super.onDestroy()
  }

  private fun createChannel() {
    if (Build.VERSION.SDK_INT >= 26) {
      val ch =
          NotificationChannel(CHANNEL, "Fleet agent", NotificationManager.IMPORTANCE_MIN).apply {
            description = "Keeps WiFi device management reachable"
          }
      getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
    }
  }

  private fun notification(): Notification {
    val b =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
    return b.setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle("Hearthpane fleet agent")
        .setContentText("Manage this Portal over WiFi")
        .setOngoing(true)
        .build()
  }

  companion object {
    private const val TAG = "ImmortalFleet"
    private const val MANIFEST_ATTEMPTS = 5
    private val manifestCleanup by lazy {
      Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fleet-manifest").apply { isDaemon = true } }
    }

    /** Off the main thread, and never able to stop the agent from starting. */
    private fun retireManifest(app: Context, delayMs: Long = 0, attemptsLeft: Int = MANIFEST_ATTEMPTS) {
      runCatching {
            manifestCleanup.schedule({
              val again = runCatching { FleetConfig.retireManifest(app) }
                  .onFailure { Log.w(TAG, "fleet manifest cleanup failed", it) }
                  .getOrNull()
              if (again != null && attemptsLeft > 1) retireManifest(app, again, attemptsLeft - 1)
            }, delayMs, TimeUnit.MILLISECONDS)
          }
          .onFailure { Log.w(TAG, "fleet manifest cleanup not scheduled", it) }
    }

    /**
     * One process-wide thread for [RemoteDiscovery]: start and stop stay in call order across
     * service instances, so a quick destroy/recreate can't tear down the newer advert.
     */
    private val discovery: ExecutorService by lazy {
      Executors.newSingleThreadExecutor { r -> Thread(r, "fleet-discovery").apply { isDaemon = true } }
    }
    private const val CHANNEL = "fleet_agent"
    private const val NOTIF_ID = 4711

    /**
     * Pick up any kit-written provisioning, then start the agent if it's enabled.
     * A no-op on an un-provisioned device. Safe to call repeatedly.
     */
    fun ensureRunning(context: Context) {
      runCatching {
            FleetConfig.applyPendingProvisioning(context)
            retireManifest(context.applicationContext ?: context)
            // Start the agent if fleet management is provisioned OR the phone remote has
            // been turned on — the remote rides on this same service as its transport.
            if (!FleetConfig.isEnabled(context) && !RemotePairing.isEnabled(context)) return
            val intent = Intent(context, FleetAgentService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
          }
          .onFailure { Log.w(TAG, "ensureRunning failed", it) }
    }
  }
}
