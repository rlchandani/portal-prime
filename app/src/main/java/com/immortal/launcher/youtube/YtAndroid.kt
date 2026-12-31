/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.youtube

import android.content.Context
import com.immortal.launcher.BuildConfig
import com.immortal.launcher.HomeConnectivity
import com.immortal.launcher.Http
import com.immortal.launcher.SealedFileDamagedException
import com.immortal.launcher.SealingKeys
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Android wiring for [YouTubeMusicLibrary]: Keystore-encrypted token file, OkHttp, BuildConfig client. */
object YtAndroid {
  private const val DIR = "youtube"
  private const val ACCOUNTS_FILE = "accounts.bin"
  private const val CACHE_DIR = "cache"

  /** Lives as long as the process, like the library. */
  private val retries = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  @Volatile private var instance: YouTubeMusicLibrary? = null

  /** The process-wide library (one token store, one search budget). */
  fun library(context: Context): YouTubeMusicLibrary =
      instance ?: synchronized(this) {
        instance ?: create(context.applicationContext).also { instance = it }
      }

  private fun create(context: Context): YouTubeMusicLibrary {
    // noBackupFilesDir: excluded from Android auto-backup; fleet backups copy only shared_prefs.
    val root = File(context.noBackupFilesDir, DIR)
    return YouTubeMusicLibrary(
        client = YtOAuthClient(BuildConfig.YT_OAUTH_CLIENT_ID, BuildConfig.YT_OAUTH_CLIENT_SECRET),
        transport = YtOkHttpTransport(),
        secureStore = YtKeystoreSecureStore(File(root, ACCOUNTS_FILE)),
        cacheStore = YtFileCacheStore(File(root, CACHE_DIR)),
        clock = YtClock.SYSTEM,
        later = { delayMs, task -> retries.launch { delay(delayMs); task() } },
        online = { HomeConnectivity.isConnected(context) },
    )
  }
}

/**
 * AES-256-GCM file encrypted with a non-exportable Android Keystore key. Layout:
 * `[version][iv length][iv][ciphertext+tag]`. Writes go through a temp file + rename.
 *
 * [load] throws when the file can't be opened: for good when the key is lost (app data cleared, Keystore reset), or just
 * now when the Keystore doesn't answer. Use [com.immortal.launcher.readSealed] to tell them apart, and don't [save] over
 * a file that may still be good. [sharing] lists every file sealed with [alias]; the key isn't replaced lightly while
 * one exists. The list of removed accounts is plain text next to [file].
 */
internal class YtKeystoreSecureStore(
    private val file: File,
    private val alias: String = DEFAULT_ALIAS,
    private val sharing: () -> List<File> = { listOf(file) },
    private val keys: SealingKeys = SealingKeys.android,
) : YtSecureStore {
  private val removedFile = File(file.parentFile, file.name + ".removed")

  override fun load(): String? {
    if (!file.isFile) return null
    val bytes = file.readBytes()
    if (bytes.size < 2 || bytes[0] != VERSION) throw SealedFileDamagedException("unsupported account file")
    val ivLength = bytes[1].toInt()
    if (ivLength <= 0 || bytes.size < 2 + ivLength) throw SealedFileDamagedException("truncated account file")
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, keys.toOpen(alias), GCMParameterSpec(TAG_BITS, bytes, 2, ivLength))
    return String(cipher.doFinal(bytes, 2 + ivLength, bytes.size - 2 - ivLength), Charsets.UTF_8)
  }

  override fun save(text: String) {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, keys.toSeal(alias) { sharing().any { it.isFile } })
    val iv = cipher.iv
    val sealed = cipher.doFinal(text.toByteArray(Charsets.UTF_8))
    file.replaceWith(byteArrayOf(VERSION, iv.size.toByte()) + iv + sealed)
  }

  override fun clear() = file.deleteOrThrow()

  override fun loadRemoved(): String? = if (removedFile.exists()) removedFile.readText() else null

  override fun saveRemoved(text: String?) =
      if (text == null) removedFile.deleteOrThrow() else removedFile.replaceWith(text.toByteArray(Charsets.UTF_8))

  private companion object {
    const val DEFAULT_ALIAS = "immortal.youtube.accounts"
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val TAG_BITS = 128
    const val VERSION: Byte = 1
  }
}

/**
 * Writes [bytes] through a temp file, so there is always the old file or the new one. Throws when that fails. They are
 * flushed to the disk before the rename: a power cut just after it could otherwise leave an empty file. That can take a
 * while, so not for the main thread.
 */
internal fun File.replaceWith(bytes: ByteArray, sync: (FileOutputStream) -> Unit = { it.fd.sync() }) {
  val dir = parentFile
  if (dir != null && !dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create directory")
  val temp = File(dir, "$name.tmp")
  try {
    FileOutputStream(temp).use {
      it.write(bytes)
      sync(it)
    }
    if (!temp.renameTo(this)) throw IOException("cannot replace file")
  } catch (e: IOException) {
    temp.delete()
    throw e
  }
}

/** Throws when the file is still there afterwards. */
internal fun File.deleteOrThrow() {
  if (!delete() && exists()) throw IOException("cannot delete file")
}

/**
 * OkHttp transport. Failures are rethrown as a fixed-message [IOException] so no URL, header or
 * body can reach a log or crash report through the exception chain; cancelling the coroutine
 * cancels the call.
 */
class YtOkHttpTransport(private val client: OkHttpClient = DEFAULT_CLIENT) : YtHttpTransport {

  override suspend fun execute(request: YtHttpRequest): YtHttpResponse = suspendCancellableCoroutine { cont ->
    val call = client.newCall(build(request))
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
      override fun onFailure(call: Call, e: IOException) {
        cont.resumeWithException(IOException(FAILURE))
      }

      override fun onResponse(call: Call, response: Response) {
        val result = try {
          response.use { YtHttpResponse(it.code, it.body?.string().orEmpty()) }
        } catch (e: IOException) {
          cont.resumeWithException(IOException(FAILURE))
          return
        }
        cont.resume(result)
      }
    })
  }

  private fun build(request: YtHttpRequest): Request {
    val builder = Request.Builder().url(request.url).header("User-Agent", Http.DEFAULT_UA)
    request.headers.forEach { (k, v) -> builder.header(k, v) }
    val form = request.form
    if (form == null) return builder.method(request.method, null).build()
    val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
    return builder.method(request.method, body).build()
  }

  private companion object {
    const val FAILURE = "YouTube request failed"
    val DEFAULT_CLIENT: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
  }
}
