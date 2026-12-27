/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.immortal.launcher.youtube.YtSecureStore
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Where the keys of sealed files live: the Android Keystore, or a fake in tests. Any call may throw. */
internal interface KeySource {
  /** Null when there is no such key, and on Android also when the Keystore service can't be reached. */
  fun find(alias: String): SecretKey?
  /** Makes a new key. One that has this alias already is replaced, and everything sealed with it is lost. */
  fun create(alias: String): SecretKey
  fun delete(alias: String)
}

/** The Keystore doesn't answer properly right now. The file is as good as before and may open later. */
internal class SealingKeyUnavailableException(why: String) : IOException("sealing key unavailable: $why")

/** The Keystore works and doesn't have the key: what it sealed can never be opened again. */
internal class SealingKeyLostException : IOException("sealing key lost")

/** The file isn't one that was written here. */
internal class SealedFileDamagedException(why: String) : IOException(why)

/**
 * The one way to a key for sealed files. A key that seems to be missing may only be out of reach for a moment, and making
 * a new one then destroys the old one with every file it sealed. So opening a file never makes a key, and sealing one
 * does only when no file needs the old key, or when the Keystore was seen working without it. One lock for the process:
 * two first writes can't replace each other's key.
 *
 * Only a key that isn't found is waited for, and what came of it is remembered for a while: some callers ask for every
 * packet. A look that throws (a damaged key) fails at once. Where [mayWait] is false (the main thread) nothing is ever
 * waited for, so there a key is lost only when another thread found that out.
 */
internal class SealingKeys(
    private val source: KeySource,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val nowMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    val mayWait: () -> Boolean = { true },
    private val warn: (String) -> Unit = { Log.w(TAG, it) },
) {
  private enum class Outcome { AWAY, LOST }
  private class Remembered(val outcome: Outcome, val untilMs: Long)

  private val lock = ReentrantLock()
  /** By alias: how waiting for a key ended. Gone as soon as the key is there, or is made or deleted. */
  private val remembered = ConcurrentHashMap<String, Remembered>()

  /** Throws [SealingKeyLostException] or [SealingKeyUnavailableException] when there is no key. */
  fun toOpen(alias: String): SecretKey =
      existing(alias) { exclusively { existing(alias) { search(alias) } } } ?: throw SealingKeyLostException()

  /** [inUse]: whether any file sealed with [alias] exists, also one that belongs to somebody else. */
  fun toSeal(alias: String, inUse: () -> Boolean): SecretKey = look(alias) ?: exclusively {
    val needed = inUse()
    val found = if (needed) existing(alias) { search(alias) } else look(alias)
    found ?: create(alias).also {
      if (needed) warn("the sealing key was lost; files sealed with it can't be opened any more")
    }
  }

  /** Deletes the key: nothing sealed with it can be opened again. */
  fun forget(alias: String) {
    source.delete(alias)
    remembered.remove(alias)
  }

  /** The key if one look finds it, or what is remembered about it, or else what [otherwise] comes to. Null: lost. */
  private fun existing(alias: String, otherwise: () -> SecretKey?): SecretKey? {
    look(alias)?.let { return it }
    return when (remembered[alias]?.takeIf { nowMs() < it.untilMs }?.outcome) {
      Outcome.LOST -> null
      Outcome.AWAY -> throw SealingKeyUnavailableException("no answer a moment ago")
      null -> otherwise()
    }
  }

  /** After a look that found nothing. The key, or null only when looks before and after a good probe both found none. */
  private fun search(alias: String): SecretKey? {
    if (!mayWait()) throw SealingKeyUnavailableException("not waited for on this thread")
    repeat(TRIES) {
      pause(PAUSE_MS)
      look(alias)?.let { return it }
    }
    val working = works()
    if (working) look(alias)?.let { return it }
    remembered[alias] = Remembered(if (working) Outcome.LOST else Outcome.AWAY, nowMs() + AWAY_MS)
    if (!working) throw SealingKeyUnavailableException("no answer")
    return null
  }

  private fun <T> exclusively(block: () -> T): T {
    if (!lock.tryLock()) {
      if (!mayWait()) throw SealingKeyUnavailableException("busy")
      lock.lock()
    }
    try {
      return block()
    } finally {
      lock.unlock()
    }
  }

  /** Makes, finds and deletes a key of its own: a Keystore out of reach answers "no such key" to everything. */
  private fun works(): Boolean = runCatching {
    source.create(PROBE)
    (source.find(PROBE) != null).also { source.delete(PROBE) }
  }.getOrDefault(false)

  // Only the kind of an exception goes on: its text isn't vetted.
  private fun look(alias: String): SecretKey? = try {
    source.find(alias)?.also { remembered.remove(alias) }
  } catch (e: Exception) {
    throw SealingKeyUnavailableException(e.javaClass.simpleName)
  }

  private fun create(alias: String): SecretKey = try {
    source.create(alias).also { remembered.remove(alias) }
  } catch (e: Exception) {
    throw SealingKeyUnavailableException(e.javaClass.simpleName)
  }

  companion object {
    private const val TAG = "HearthpaneKeys"
    const val PROBE = "hearthpane.keystore.probe"
    private const val TRIES = 3
    private const val PAUSE_MS = 100L
    private const val AWAY_MS = 5_000L
    val android = SealingKeys(AndroidKeySource, mayWait = { offMainThread() })

    /** True also in JVM tests, which have no main thread. */
    fun offMainThread(): Boolean = runCatching {
      Looper.getMainLooper()?.let { it != Looper.myLooper() } ?: true
    }.getOrDefault(true)

    /** Whether what failed to open with [e] is lost for good, rather than out of reach. */
    fun isGone(e: Throwable): Boolean = e is SealingKeyLostException || e is AEADBadTagException || e is SealedFileDamagedException
  }
}

private object AndroidKeySource : KeySource {
  private const val KEYSTORE = "AndroidKeyStore"
  private const val KEY_BITS = 256

  private fun store(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

  override fun find(alias: String): SecretKey? = store().getKey(alias, null) as? SecretKey

  override fun create(alias: String): SecretKey {
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
    generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(KEY_BITS)
        .build())
    return generator.generateKey()
  }

  override fun delete(alias: String) = store().deleteEntry(alias)
}

/** What reading a sealed file came to. Whoever gets [Later] must not write over the file. */
internal sealed interface SealedRead {
  /** [text] is null when there is no file. */
  class Text(val text: String?) : SealedRead
  /** There is a file, but it can never be opened again. */
  object Gone : SealedRead
  /** It can't be read now and may be later. */
  object Later : SealedRead
}

internal fun YtSecureStore.readSealed(): SealedRead = try {
  SealedRead.Text(load())
} catch (e: Exception) {
  if (SealingKeys.isGone(e)) SealedRead.Gone else SealedRead.Later
}

/** What [decode] makes of the text (null for no file or one that is lost), or null when it can't be read now. */
internal fun <T : Any> YtSecureStore.readSealedAs(decode: (String?) -> T): T? = when (val read = readSealed()) {
  is SealedRead.Text -> decode(read.text)
  SealedRead.Gone -> decode(null)
  SealedRead.Later -> null
}
