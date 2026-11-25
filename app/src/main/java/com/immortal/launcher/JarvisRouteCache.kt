/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context

/**
 * A boolean resolved at most once and then memoized, with explicit invalidation. Resolve-once: the first [get] runs
 * [resolve] and remembers it; later calls reuse the memo, so a hot path pays the underlying cost once rather than
 * every time. [invalidate] drops the memo so the next [get] re-resolves — a cached `false` is therefore never served
 * after the backing state changes. Thread-safe: [get] and [invalidate] may arrive from different threads.
 */
internal class ResolveOnceFlag(private val resolve: () -> Boolean) {
  private val lock = Any()
  private var cached: Boolean? = null

  fun get(): Boolean = synchronized(lock) { cached ?: resolve().also { cached = it } }

  fun invalidate() {
    synchronized(lock) { cached = null }
  }
}

/**
 * Caches whether Jarvis's floating-card activity is installed so the per-wake launch path does not pay a
 * PackageManager binder IPC on every wake. It resolves once on first use — lazily registering a package-change
 * listener — then reuses the result until an install, update or removal of the Jarvis package invalidates it. So a
 * freshly installed or updated Jarvis is always picked up on the next wake, and a stale "not installed" is never
 * served.
 *
 * Both collaborators are injected so the resolve-once / invalidate-on-change contract is unit-testable without
 * Android: [subscribe] wires a package-change callback and returns whether it registered; [resolveInstalled] performs
 * the one real lookup. Until a listener is registered (e.g. a failed [subscribe]) every call resolves live and nothing
 * is cached, so a later install can still be observed.
 */
internal class JarvisRouteCache(
    private val subscribe: (Context, onPackageChanged: () -> Unit) -> Boolean,
    private val resolveInstalled: (Context) -> Boolean,
) {
  private val registrationLock = Any()
  @Volatile private var application: Context? = null
  private val flag = ResolveOnceFlag { application?.let { resolveInstalled(it) } ?: false }

  /** True when Jarvis's float activity is installed — from cache once a package-change listener is registered. */
  fun floatInstalled(context: Context): Boolean {
    if (!register(context)) return resolveInstalled(context)
    return flag.get()
  }

  // Register the package-change listener exactly once, binding the application context used for every cached resolve.
  // Returns whether a listener is active; a false result means callers resolve live until one registers.
  private fun register(context: Context): Boolean {
    application?.let { return true }
    val app = context.applicationContext ?: context
    return synchronized(registrationLock) {
      application?.let { return@synchronized true }
      if (subscribe(app, flag::invalidate)) {
        application = app
        true
      } else {
        false
      }
    }
  }
}
