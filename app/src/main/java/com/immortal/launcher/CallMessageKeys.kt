/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString

/** The at-rest data key for this Portal's video messages. */
internal object CallMessageKeys {
  private val box = CallMessageKeyBox(SealingKeys.android)

  /** For opening a stored message. */
  fun dataKey(dir: File): ByteArray = box.open(dir)

  /** For storing a new message. */
  fun dataKeyForNew(dir: File): ByteArray = box.forNew(dir)

  /** Delete-all also forgets the key: nothing old can be decrypted again. */
  fun forget(dir: File) = box.forget(dir)
}

/**
 * 32 random bytes, kept only wrapped by a non-exportable Android Keystore AES key (so a copied file set is useless off
 * this Portal). The wrapped blob lives inside the protected store directory. Unwrapped once per process.
 */
internal class CallMessageKeyBox(private val keys: SealingKeys, private val warn: (String) -> Unit = { Log.w(TAG, it) }) {
  @Volatile private var cached: ByteArray? = null

  /** Never makes a key: a stored message has one already, or can't be opened. On the main thread it never waits. */
  fun open(dir: File): ByteArray = cached ?: if (keys.mayWait()) openSynced(dir) else unwrap(File(dir, BLOB))

  @Synchronized
  private fun openSynced(dir: File): ByteArray = cached ?: unwrap(File(dir, BLOB)).also { cached = it }

  /**
   * The same key, or a new one when there is none yet or the old one is lost for good (its messages are then lost
   * either way, and new ones must work again). Throws, and changes nothing, while the Keystore is only out of reach.
   */
  @Synchronized
  fun forNew(dir: File): ByteArray {
    cached?.let { return it }
    val blob = File(dir, BLOB)
    if (!blob.exists()) return create(blob).also { cached = it }
    return try {
      open(dir)
    } catch (e: Exception) {
      if (!SealingKeys.isGone(e)) throw e
      warn("message key lost (${e.javaClass.simpleName}); older messages can't be opened any more")
      create(blob).also { cached = it }
    }
  }

  @Synchronized
  fun forget(dir: File) {
    cached = null
    File(dir, BLOB).delete()
    runCatching { keys.forget(ALIAS) }.onFailure { warn("message key not deleted (${it.javaClass.simpleName})") }
  }

  private fun create(blob: File): ByteArray {
    val key = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
    val c = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, keys.toSeal(ALIAS) { blob.exists() }) }
    val wrapped = c.iv + c.doFinal(key)
    val tmp = File(blob.parentFile, "$BLOB.tmp")
    tmp.writeText(wrapped.toByteString().base64())
    if (!tmp.renameTo(blob)) throw IOException("could not store the message key")
    return key
  }

  private fun unwrap(blob: File): ByteArray {
    if (!blob.exists()) throw SealedFileDamagedException("no message key")
    val wrapped = blob.readText().decodeBase64()?.toByteArray()
    if (wrapped == null || wrapped.size <= IV_BYTES) throw SealedFileDamagedException("damaged message key")
    val c = Cipher.getInstance(TRANSFORMATION)
    c.init(Cipher.DECRYPT_MODE, keys.toOpen(ALIAS), GCMParameterSpec(GCM_BITS, wrapped, 0, IV_BYTES))
    return c.doFinal(wrapped, IV_BYTES, wrapped.size - IV_BYTES)
  }

  private companion object {
    const val TAG = "HearthpaneCallMsg"
    const val ALIAS = "hearthpane_vmsg_v1"
    const val BLOB = "key.bin"
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val GCM_BITS = 128
    const val IV_BYTES = 12
    const val KEY_BYTES = 32
  }
}
