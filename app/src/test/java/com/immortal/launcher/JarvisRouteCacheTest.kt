/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

/**
 * The Jarvis float-route cache: resolve the "is it installed?" lookup once instead of per wake, re-resolve only when a
 * package change invalidates it, and never serve a stale "not installed" after Jarvis is installed/updated.
 */
class JarvisRouteCacheTest {
  // The injected collaborators never dereference the Context, so a bare mock is enough off-device.
  private val context: Context = mock(Context::class.java)

  @Test fun resolvesOnceAndReusesTheResult() {
    var resolves = 0
    val cache = JarvisRouteCache(
        subscribe = { _, _ -> true },
        resolveInstalled = { resolves++; true },
    )

    assertTrue(cache.floatInstalled(context))
    assertTrue(cache.floatInstalled(context))
    assertTrue(cache.floatInstalled(context))

    assertEquals("resolved once despite three calls", 1, resolves)
  }

  @Test fun reResolvesAfterAPackageChangeInvalidation() {
    var resolves = 0
    var onPackageChanged: (() -> Unit)? = null
    val cache = JarvisRouteCache(
        subscribe = { _, invalidate -> onPackageChanged = invalidate; true },
        resolveInstalled = { resolves++; true },
    )

    cache.floatInstalled(context)
    cache.floatInstalled(context)
    assertEquals(1, resolves)

    onPackageChanged!!() // a PACKAGE_ADDED/REPLACED/REMOVED for the Jarvis package

    cache.floatInstalled(context)
    assertEquals("re-resolved after the package change", 2, resolves)
  }

  @Test fun neverServesAStaleNotInstalled() {
    var installed = false
    var onPackageChanged: (() -> Unit)? = null
    val cache = JarvisRouteCache(
        subscribe = { _, invalidate -> onPackageChanged = invalidate; true },
        resolveInstalled = { installed },
    )

    assertFalse("Jarvis absent at first resolve", cache.floatInstalled(context))

    installed = true          // Jarvis gets installed...
    onPackageChanged!!()      // ...and its PACKAGE_ADDED invalidates the cached false

    assertTrue("install picked up, not a stale 'not installed'", cache.floatInstalled(context))
  }

  @Test fun resolvesLiveWhenNoListenerCouldRegister() {
    var installed = false
    var resolves = 0
    val cache = JarvisRouteCache(
        subscribe = { _, _ -> false }, // registration failed: nothing to invalidate a cached value
        resolveInstalled = { resolves++; installed },
    )

    assertFalse(cache.floatInstalled(context))
    installed = true
    // Without a listener the result must not be cached, so a later install is still observed.
    assertTrue(cache.floatInstalled(context))
    assertEquals("resolved live each call while unregistered", 2, resolves)
  }
}
