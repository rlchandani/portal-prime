/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/** A throwaway self-signed certificate, made by the JDK's keytool for each test run: no key is kept in the repo. */
internal class RoomLookCertificate(subjectAltName: String) {
  private val password = "fixture".toCharArray()
  private val keys: KeyStore = make(subjectAltName)

  val server: SSLContext = SSLContext.getInstance("TLS").apply {
    val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password) }
    init(km.keyManagers, null, null)
  }

  /** A client whose only trusted authority is this certificate. */
  val trusting: OkHttpClient by lazy {
    val anchors = KeyStore.getInstance("PKCS12").apply { load(null, null); setCertificateEntry("ca", keys.getCertificate(ALIAS)) }
    val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(anchors) }
        .trustManagers.filterIsInstance<X509TrustManager>().single()
    val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
    OkHttpClient.Builder().sslSocketFactory(context.socketFactory, tm).build()
  }

  private fun make(san: String): KeyStore {
    val dir = Files.createTempDirectory("room-look").toFile()
    val file = File(dir, "keys.p12")
    val output = File(dir, "keytool.txt") // not a pipe: reading that would wait for the tool, without the limit below
    val tool = File(System.getProperty("java.home"), "bin/keytool").path
    val process = ProcessBuilder(tool, "-genkeypair", "-alias", ALIAS, "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
        "-dname", "CN=fixture", "-ext", "san=$san", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", String(password))
        .redirectErrorStream(true).redirectOutput(output).start()
    val ended = process.waitFor(60, TimeUnit.SECONDS)
    if (!ended) process.destroyForcibly()
    check(ended && process.exitValue() == 0) { "keytool: ${output.readText()}" }
    return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password) } }.also { dir.deleteRecursively() }
  }

  companion object {
    private const val ALIAS = "fixture"
    const val HOST = "127.0.0.1"
    val local by lazy { RoomLookCertificate("ip:$HOST") }
  }
}
