/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import org.json.JSONObject

/** One installable catalog entry (schema v2 — all v2 fields optional/additive). */
data class CatalogApp(
    val name: String,
    val packageName: String,
    val source: String, // "fdroid" | "url"
    val fdroidId: String?,
    val apkUrl: String?,
    val versionCode: Long?, // optional pin (e.g. the arm64 build of a multi-ABI app)
    val versionUrl: String? = null, // optional: a JSON URL to live-resolve the latest versionCode (url source)
    val description: String,
    val category: String,
    val minSdk: Int? = null,
    val longDescription: String? = null,
    val iconUrl: String? = null,
    val author: String? = null,
    val homepage: String? = null,
    val submittedBy: String? = null,
    val devices: List<String> = emptyList(), // empty = every Portal
    /** When set (a request-supplied URL), every download hop must be one of these hosts. */
    val downloadHosts: Set<String>? = null,
)

/** Broadcast action the PackageInstaller session reports status to. */
const val STORE_INSTALL_ACTION = "com.immortal.launcher.STORE_INSTALL_STATUS"
const val STORE_EXTRA_PKG = "pkg"

/**
 * Catalog loader + installer. Reads the JSON catalog (from a hosted URL, with a
 * bundled asset fallback), resolves each entry to a concrete APK URL —
 * F-Droid entries are resolved live via the F-Droid API so they never go
 * stale — downloads it, and installs via [PackageInstaller]. Installs still
 * require the user-confirm dialog unless the device's verifier is disabled
 * (see the provisioning kit).
 */
object StoreCatalog {
  // Point this at your hosted catalog (e.g. a GitHub raw URL). Falls back to the
  // bundled assets/catalog.json if the network copy can't be reached.
  private const val CATALOG_URL =
      "https://raw.githubusercontent.com/starbrightlab/immortal/main/catalog.json"

  private val io = Executors.newSingleThreadExecutor()
  // Catalog browsing cannot queue behind APK downloads or F-Droid update checks.
  private val catalogIo = Executors.newSingleThreadExecutor()
  private val catalogSnapshots = CatalogSnapshotDelivery<CatalogApp>()
  private val updateIo = Executors.newSingleThreadExecutor()
  // One scan at a time on updateIo, so this limit holds for all version requests together.
  private val versionRequests = storeVersionThreads()
  private val updateRequests = CatalogRequestDelivery<CatalogUpdateRequest, Pair<String, Long>>()
  // Lazy so touching the pure helpers (parse/resolveApkUrl) in a unit test doesn't
  // eagerly construct a main-looper Handler (unavailable off-device).
  private val main by lazy { Handler(Looper.getMainLooper()) }

  private const val TAG = "ImmortalStore"

  fun loadCatalog(context: Context, onResult: (List<CatalogApp>) -> Unit): () -> Unit {
    val interest = catalogSnapshots.subscribe(onResult)
    interest.snapshot?.let { ready -> main.post { onResult(ready) } }
    if (!interest.startLoad) return interest.cancel
    val appContext = context.applicationContext
    catalogIo.execute {
      try {
      // Asset-first: the bundled catalog always renders instantly and offline,
      // so the store is never empty even if the network or remote file fails.
      val bundled =
          runCatching {
                appContext.assets.open("catalog.json").use { it.readBytes().toString(Charsets.UTF_8) }
              }
              .mapCatching { parse(it) }
              .onFailure { android.util.Log.w(TAG, "bundled catalog failed", it) }
              .getOrDefault(emptyList())
      if (bundled.isNotEmpty() && interest.snapshot == null) publishCatalog(bundled)

      // Then refresh from the hosted catalog if reachable and newer-shaped.
      val remote =
          runCatching { httpGet(CATALOG_URL) }
              .onFailure { android.util.Log.w(TAG, "remote catalog fetch failed", it) }
              .mapCatching { parse(it) }
              .onFailure { android.util.Log.w(TAG, "remote catalog parse failed", it) }
              .getOrDefault(emptyList())
      android.util.Log.i(TAG, "catalog loaded: bundled=${bundled.size} remote=${remote.size}")
      val finalCatalog = retainedCatalogSnapshot(remote, interest.snapshot, bundled)
      catalogSnapshots.complete(finalCatalog).forEach { callback ->
        main.post { callback(finalCatalog) }
      }
      } catch (error: Throwable) {
        catalogSnapshots.complete(interest.snapshot.orEmpty()).forEach { callback ->
          main.post { callback(interest.snapshot.orEmpty()) }
        }
        android.util.Log.w(TAG, "catalog refresh failed", error)
      }
    }
    return interest.cancel
  }

  private fun publishCatalog(apps: List<CatalogApp>) {
    catalogSnapshots.publish(apps).forEach { callback -> main.post { callback(apps) } }
  }

  internal fun parse(json: String): List<CatalogApp> {
    val out = mutableListOf<CatalogApp>()
    val cats = JSONObject(json).getJSONArray("categories")
    for (i in 0 until cats.length()) {
      val cat = cats.getJSONObject(i)
      val catName = cat.getString("name")
      val apps = cat.getJSONArray("apps")
      for (j in 0 until apps.length()) {
        val a = apps.getJSONObject(j)
        val devicesArr = a.optJSONArray("devices")
        out +=
            CatalogApp(
                name = a.getString("name"),
                packageName = a.getString("packageName"),
                source = a.optString("source", "fdroid"),
                fdroidId = a.optString("fdroidId").ifBlank { null },
                apkUrl = a.optString("apkUrl").ifBlank { null },
                versionCode = if (a.has("versionCode") && !a.isNull("versionCode")) a.getLong("versionCode") else null,
                versionUrl = a.optString("versionUrl").ifBlank { null },
                description = a.optString("description", ""),
                category = catName,
                minSdk = if (a.has("minSdk") && !a.isNull("minSdk")) a.getInt("minSdk") else null,
                longDescription = a.optString("longDescription").ifBlank { null },
                iconUrl = a.optString("iconUrl").ifBlank { null },
                author = a.optString("author").ifBlank { null },
                homepage = a.optString("homepage").ifBlank { null },
                submittedBy = a.optString("submittedBy").ifBlank { null },
                devices =
                    (0 until (devicesArr?.length() ?: 0)).mapNotNull {
                      devicesArr?.optString(it)?.ifBlank { null }
                    },
            )
      }
    }
    // One listing per package: the Store grid keys by packageName, so a catalog listing an app in two
    // categories would crash it (duplicate LazyGrid key).
    return out.distinctBy { it.packageName }
  }

  fun isInstalled(context: Context, pkg: String): Boolean =
      runCatching { context.packageManager.getPackageInfo(pkg, 0); true }
          .getOrDefault(false)

  /** Whether [app] can run on this device (pure for tests). */
  internal fun isCompatible(minSdk: Int?, deviceSdk: Int): Boolean =
      minSdk == null || minSdk <= deviceSdk

  fun isCompatible(app: CatalogApp): Boolean = isCompatible(app.minSdk, Build.VERSION.SDK_INT)

  /** "Needs Android 11 or newer" label for an incompatible app (pure for tests). */
  internal fun incompatibleLabel(minSdk: Int): String {
    val release =
        mapOf(26 to "8", 27 to "8.1", 28 to "9", 29 to "10", 30 to "11", 31 to "12", 32 to "12",
            33 to "13", 34 to "14", 35 to "15", 36 to "16")
    return "Needs Android ${release[minSdk] ?: "API $minSdk"}+"
  }

  fun installedVersionCode(context: Context, pkg: String): Long? =
      runCatching {
            val pi = context.packageManager.getPackageInfo(pkg, 0)
            if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode
            else @Suppress("DEPRECATION") pi.versionCode.toLong()
          }
          .getOrNull()

  /**
   * Find updates for INSTALLED catalog apps: resolves the latest versionCode (see
   * [latestVersionCode]) and compares with what's on the device. Skips our own
   * package — the launcher has its own self-updater. Calls [onResult] on the main
   * thread with packageName -> latest versionCode.
   */
  fun findUpdates(
      context: Context, apps: List<CatalogApp>, installedVersions: Map<String, Long>? = null,
      onResult: (Map<String, Long>) -> Unit,
  ): () -> Unit {
    val requestKey = CatalogUpdateRequest(apps.toList(), installedVersions?.toMap())
    val interest = updateRequests.subscribe(requestKey) { onResult(it.toMap()) }
    if (!interest.startLoad) return interest.cancel
    val appContext = context.applicationContext
    updateIo.execute {
      var updates = emptyList<Pair<String, Long>>()
      StoreLoadingDiagnostics.started(requestKey.installedVersions != null)
      try {
        updates = catalogUpdates(requestKey, appContext.packageName, { pkg ->
          StoreLoadingDiagnostics.updateRead()
          installedVersionCode(appContext, pkg)
        }, { latestVersionCode(it) }, versionRequests)
      } catch (error: Throwable) {
        android.util.Log.w(TAG, "update scan failed", error)
      } finally {
        StoreLoadingDiagnostics.completed()
        val ready = updates.toList()
        updateRequests.complete(requestKey).forEach { callback ->
          main.post { callback(ready) }
        }
      }
    }
    return interest.cancel
  }

  /**
   * The newest versionCode available for [app], or null if it can't be determined.
   * Resolution order, first hit wins:
   *  1. a catalog `versionCode` — an explicit pin, authoritative for ANY source
   *     (the ABI pin for a multi-ABI F-Droid build, or a frozen version for a
   *     direct-URL app). Bump it in the catalog whenever you publish a new APK.
   *  2. a `versionUrl` — a JSON document (e.g. the app's own `version.json`) with a
   *     `versionCode` field, fetched live. This lets a self-published direct-URL
   *     app stay current with NO catalog edit per release, the same way F-Droid
   *     entries do: point `apkUrl` at a stable `releases/latest/download/...` URL
   *     and `versionUrl` at the manifest the release process already updates.
   *  3. for `fdroid` sources with neither, the suggested build from the F-Droid API.
   * A direct-URL entry with none of these carries no version metadata, so it can't
   * be update-checked — it just won't show an Update badge.
   *
   * [http] is injectable so the URL/pin paths are unit-testable without a network.
   */
  internal fun latestVersionCode(app: CatalogApp, http: (String) -> String = ::httpGet): Long? {
    app.versionCode?.let { return it }
    app.versionUrl?.let { url ->
      return runCatching { JSONObject(http(url)).getLong("versionCode") }.getOrNull()
    }
    if (app.source != "fdroid") return null
    return runCatching {
          JSONObject(http("https://f-droid.org/api/v1/packages/${app.fdroidId ?: app.packageName}"))
              .getLong("suggestedVersionCode")
        }
        .getOrNull()
  }

  /**
   * Resolve -> download -> commit. [status] is called on the main thread with
   * progress text; terminal SUCCESS/FAILURE arrives via the STORE_INSTALL_ACTION
   * broadcast handled by the host activity.
   */
  fun install(context: Context, app: CatalogApp, status: (String, String) -> Unit) {
    // Gen-1 with the daemon down: the system installer is broken, so don't even
    // download — tell the user how to re-enable installs (it's not a bug).
    if (InstallDaemon.installPaused(context)) {
      status(app.packageName, "Paused — connect to your computer to add apps")
      return
    }
    status(app.packageName, StoreInstallState.RESOLVING)
    io.execute {
      val apk = File(context.cacheDir, "${app.packageName}.apk")
      try {
        val url = resolveApkUrl(app)
        main.post { status(app.packageName, StoreInstallState.DOWNLOADING) }
        download(url, apk, app.downloadHosts)
        main.post { status(app.packageName, StoreInstallState.INSTALLING) }
        if (InstallDaemon.isAvailable(context)) {
          // Silent install via the provisioning daemon — no system dialog.
          val ok = InstallDaemon.install(context, apk, app.packageName)
          main.post { status(app.packageName, if (ok) StoreInstallState.INSTALLED else "Install failed") }
        } else {
          // Android-10 models — and Gen-1 once the overlay fix makes the stock
          // dialog visible — use the system installer dialog.
          PackageInstallSessions.commit(context, apk, STORE_INSTALL_ACTION) {
            putExtra(STORE_EXTRA_PKG, app.packageName)
          }
        }
      } catch (t: Throwable) {
        main.post { status(app.packageName, "Error: ${t.message ?: t.javaClass.simpleName}") }
      } finally {
        // The daemon and the session both hold their own copy by now; every install left a full APK in the
        // cache before (VLC is ~40 MB on a small disk; found 2026-12-05).
        apk.delete()
      }
    }
  }

  internal fun resolveApkUrl(app: CatalogApp): String {
    if (app.source == "url" && !app.apkUrl.isNullOrBlank()) return app.apkUrl!!
    val id = app.fdroidId ?: app.packageName
    // A pinned versionCode (e.g. the arm64 build of a multi-ABI app like VLC)
    // wins; otherwise resolve the current suggested build from the F-Droid API.
    val vc =
        app.versionCode
            ?: JSONObject(httpGet("https://f-droid.org/api/v1/packages/$id"))
                .getLong("suggestedVersionCode")
    return "https://f-droid.org/repo/${id}_$vc.apk"
  }

  // --- net helpers ------------------------------------------------------------
  private fun httpGet(spec: String): String {
    val c = open(spec)
    return try {
      StoreMetadataHttp.readText(c)
    } finally {
      c.disconnect()
    }
  }

  /** Download [spec] to [dest]. Internal so the fleet agent's headless install can
   *  reuse the exact same fetch (resolve via [resolveApkUrl], then download). */
  internal fun download(spec: String, dest: File, allowedHosts: Set<String>? = null) {
    ApkDownloadHttp.download(openFollowing(spec, allowedHosts), dest)
  }

  /**
   * Follows redirects by hand so each hop is checked: never https -> http, at most
   * [ApkDownloadHttp.MAX_REDIRECTS] hops, and with [allowedHosts] every hop must be one of them.
   */
  private fun openFollowing(spec: String, allowedHosts: Set<String>?): HttpURLConnection {
    if (allowedHosts != null && !ApkUrlPolicy.isAllowed(spec, allowedHosts)) throw IOException("APK host not allowed")
    var current = spec
    repeat(ApkDownloadHttp.MAX_REDIRECTS + 1) {
      val c = open(current)
      c.instanceFollowRedirects = false
      val status = c.responseCode
      if (status !in ApkDownloadHttp.REDIRECTS) return c
      val location = c.getHeaderField("Location")
      c.disconnect()
      current = ApkDownloadHttp.nextHop(current, location, allowedHosts) ?: throw IOException("APK redirect refused")
    }
    throw IOException("APK redirect limit exceeded")
  }

  private fun open(spec: String): HttpURLConnection {
    val c = URL(spec).openConnection() as HttpURLConnection
    c.connectTimeout = 10000
    c.readTimeout = 30000
    c.instanceFollowRedirects = true
    c.setRequestProperty("User-Agent", "PortalStore/1.0")
    return c
  }
}
