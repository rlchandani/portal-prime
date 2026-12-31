/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Identifies the installed-state read for this catalog and Activity visit. */
internal data class InstalledCatalogRequest(
    val apps: List<CatalogApp>, val resume: Int, val installedEpoch: Int,
)

internal data class InstalledCatalogSnapshot(
    val request: InstalledCatalogRequest, val versions: Map<String, Long>,
) {
  fun versionsFor(current: InstalledCatalogRequest): Map<String, Long>? =
      versions.takeIf { request == current }
}

/** Snapshot-based scans must not share results with a different installed state. */
internal data class CatalogUpdateRequest(
    val apps: List<CatalogApp>, val installedVersions: Map<String, Long>?,
)

/** Few enough to stay polite: most entries ask the same server. */
internal const val STORE_VERSION_REQUESTS_AT_ONCE = 4

/** Threads for the version requests of one scan. They end when there is nothing left to ask. */
internal fun storeVersionThreads(): ThreadPoolExecutor =
    ThreadPoolExecutor(STORE_VERSION_REQUESTS_AT_ONCE, STORE_VERSION_REQUESTS_AT_ONCE, 5, TimeUnit.SECONDS,
        LinkedBlockingQueue()) { task -> Thread(task, "store-version").apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }

/**
 * Finds the installed apps first, then asks for their latest versions on [requests]. The result
 * keeps the catalog order. A request that fails is one missing update, not a failed scan.
 */
internal fun catalogUpdates(
    request: CatalogUpdateRequest,
    ownPackage: String,
    readInstalled: (String) -> Long?,
    readLatest: (CatalogApp) -> Long?,
    requests: Executor = Executor { it.run() },
): List<Pair<String, Long>> {
  val asked = request.apps.mapNotNull { app ->
    if (app.packageName == ownPackage) return@mapNotNull null
    // A missing entry in a supplied snapshot means not installed, never "query again".
    val installed = if (request.installedVersions != null)
      request.installedVersions[app.packageName] else readInstalled(app.packageName)
    if (installed == null) null else AskedVersion(app.packageName, installed,
        FutureTask(Callable<Long?> { readLatest(app) }))
  }
  asked.forEach { requests.execute(it.latest) }
  return asked.mapNotNull { app ->
    app.answer()?.takeIf { it > app.installed }?.let { app.packageName to it }
  }
}

private class AskedVersion(val packageName: String, val installed: Long, val latest: FutureTask<Long?>) {
  fun answer(): Long? = try {
    latest.get()
  } catch (failed: ExecutionException) {
    // An Error is not a server that didn't answer: let the scan report it.
    (failed.cause as? Error)?.let { throw it }
    null
  }
}
