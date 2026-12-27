/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.security.KeyStoreException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** A Keystore with real AES keys that can misbehave the ways Android's does. */
internal class FakeKeySource : KeySource {
  val keys = ConcurrentHashMap<String, SecretKey>()
  /** Aliases of the keys made, without the probe's. */
  val created = CopyOnWriteArrayList<String>()
  /** How many of the next lookups find nothing. */
  val misses = AtomicInteger()
  /** The service is out of reach: Android then says "no such key", and making one fails. */
  @Volatile var unreachable = false
  /** How many of the next lookups throw, before any of [misses]. */
  val failures = AtomicInteger()
  /** How often it was tried out with a key made for that. */
  val probes = AtomicInteger()
  /** Looking up a key of ours throws. */
  @Volatile var failing = false

  override fun find(alias: String): SecretKey? {
    if (alias != SealingKeys.PROBE && failures.getAndUpdate { maxOf(0, it - 1) } > 0) throw KeyStoreException("secret detail")
    if (unreachable || (alias != SealingKeys.PROBE && misses.getAndUpdate { maxOf(0, it - 1) } > 0)) return null
    if (failing && alias != SealingKeys.PROBE) throw KeyStoreException("secret detail")
    return keys[alias]
  }

  override fun create(alias: String): SecretKey {
    if (alias == SealingKeys.PROBE) probes.incrementAndGet()
    if (unreachable) throw IllegalStateException("secret detail")
    if (alias != SealingKeys.PROBE) created += alias
    val bytes = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
    return SecretKeySpec(bytes, "AES").also { keys[alias] = it }
  }

  override fun delete(alias: String) { keys.remove(alias) }

  var pauses = 0
  /** Every look at the clock is a minute later, so no failure is remembered. */
  private var clock = 0L

  fun sealingKeys(now: () -> Long = { clock += 60_000L; clock }, mayWait: () -> Boolean = { true },
                  warn: (String) -> Unit = {}) =
      SealingKeys(this, pause = { pauses++ }, nowMs = now, mayWait = mayWait, warn = warn)
}
