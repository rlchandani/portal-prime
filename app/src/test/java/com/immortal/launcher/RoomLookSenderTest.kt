/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sender against a local server: what arrives, what never leaves, and what the log says. */
class RoomLookSenderTest {
  private class Seen(val port: Int, val path: String, val type: String, val body: String)

  private val seen = CopyOnWriteArrayList<Seen>()
  private val elsewhere = CopyOnWriteArrayList<String>()
  private val servers = mutableListOf<HttpServer>()
  private val threads: ExecutorService = Executors.newCachedThreadPool()
  private val logs = CopyOnWriteArrayList<String>()
  private val saved = RoomLookFixtures.MemoryStore()
  private val store = RoomLookFixtures.repository(saved)
  /** What a restart would find. */
  private val owed: List<RoomLookTarget> get() = RoomLookFixtures.repository(saved).state.owedCards
  private val pauses = CopyOnWriteArrayList<Long>()
  private val later = ArrayDeque<Pair<Long, () -> Unit>>()

  @After fun stopServers() {
    servers.forEach { it.stop(0) }
    threads.shutdownNow()
  }

  private val yes = { Long.MAX_VALUE }

  // --- the fake Home Assistant ------------------------------------------------------------------

  private fun serve(server: HttpServer, answer: (HttpExchange) -> Unit): Int {
    server.executor = threads
    server.createContext("/") { x ->
      try { answer(x) } finally { x.close() }
    }
    server.start()
    servers += server
    return server.address.port
  }

  private fun https(certificate: Certificate = good, answer: (HttpExchange) -> Unit = { reply(it, 200) }): String {
    val server = HttpsServer.create(InetSocketAddress(HOST, 0), 0)
    server.httpsConfigurator = HttpsConfigurator(certificate.server)
    return "https://$HOST:${serve(server) { x -> note(x); answer(x) }}"
  }

  private fun note(x: HttpExchange) {
    seen += Seen(x.localAddress.port, x.requestURI.path, x.requestHeaders.getFirst("Content-Type").orEmpty(),
        x.requestBody.readBytes().toString(Charsets.ISO_8859_1))
  }

  private fun reply(x: HttpExchange, status: Int, vararg headers: Pair<String, String>) {
    headers.forEach { (k, v) -> x.responseHeaders.set(k, v) }
    x.sendResponseHeaders(status, -1)
  }

  private fun sender(client: OkHttpClient = good.trusting, timeoutMs: Long = 10_000L, card: () -> ByteArray? = { jpeg(CARD) }) =
      RoomLookSender(store, { ms, task -> later.addLast(ms to task) }, card, client, timeoutMs, { pauses += it }, { logs += it })

  /** Most tests here are about the post only: any ticket for [target] will do. */
  private fun RoomLookSender.send(target: RoomLookTarget, picture: RoomLookPicture, leftMs: () -> Long): RoomLookSent =
      send(RoomLookTicket(RoomLookGrant(RoomLookFixtures.at("12:00"), 0L, 0L), target), picture, leftMs)

  private fun target(base: String) = checkNotNull(RoomLookTarget.of(base, HOOK))

  private fun picture() = checkNotNull(RoomLookPicture.of(jpeg(ROOM)))

  private fun jpeg(mark: String): ByteArray {
    fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    return b(0xFF, 0xD8, 0xFF, 0xDA, 0, 3, 1) + mark.toByteArray() + b(0xFF, 0xD9)
  }

  private fun runLater(): Long {
    val (ms, task) = later.removeFirst()
    task()
    return ms
  }

  // --- a picture that arrives --------------------------------------------------------------------

  @Test fun thePictureArrivesAsHomeAssistantExpectsIt() {
    val picture = picture()
    assertEquals(RoomLookSent.SENT, sender().send(target(https()), picture, yes))
    val s = seen.single()
    assertEquals("/api/webhook/$HOOK", s.path)
    assertTrue(s.type, s.type.startsWith("multipart/form-data; boundary="))
    assertTrue("name=\"image\"" in s.body && "image/jpeg" in s.body && ROOM in s.body)
    assertNull("dropped from memory", picture.bytes())
    assertTrue(pauses.isEmpty())
  }

  @Test fun twoMinutesLaterTheCardReplacesIt() {
    val t = target(https())
    sender().send(t, picture(), yes)
    assertEquals(listOf(t), owed)
    assertEquals(RoomLookSender.CARD_AFTER_MS, runLater())
    assertEquals(2, seen.size)
    assertTrue(CARD in seen[1].body && ROOM !in seen[1].body)
    assertTrue(owed.isEmpty())
    assertTrue(later.isEmpty())
  }

  @Test fun aNewerPicturePutsTheCardOff() {
    val sender = sender()
    val t = target(https())
    sender.send(t, picture(), yes)
    sender.send(t, picture(), yes)
    runLater()
    assertEquals("the first card is no longer due", 2, seen.size)
    runLater()
    assertTrue(CARD in seen[2].body)
  }

  @Test fun aCardThatFailsIsTriedAgain() {
    var up = true
    val base = https { reply(it, if (up) 200 else 500) }
    sender().send(target(base), picture(), yes)
    up = false
    runLater()
    assertEquals("still owed", listOf(target(base)), owed)
    up = true
    assertEquals(RoomLookSender.CARD_AGAIN_MS, runLater())
    assertTrue(owed.isEmpty())
  }

  @Test fun theCardNeverGivesUpButAsksLessOften() {
    var up = true
    val base = https { reply(it, if (up) 200 else 500) }
    sender().send(target(base), picture(), yes)
    up = false
    assertEquals(RoomLookSender.CARD_AFTER_MS, runLater())
    val minutes = List(40) { runLater() / 60_000L }
    assertEquals(listOf(1L, 2L, 4L, 8L, 16L, 30L, 30L), minutes.take(7))
    assertEquals(setOf(30L), minutes.drop(5).toSet())
    assertEquals(listOf(target(base)), owed)
    up = true
    runLater()
    assertTrue(owed.isEmpty() && later.isEmpty())
  }

  @Test fun aCardOwedFromBeforeARestartIsSentAtOnce() {
    store.oweCard(target(https()))
    sender().sendOwedCards()
    assertEquals(0L, runLater())
    assertTrue(CARD in seen.single().body)
    assertTrue(owed.isEmpty())
  }

  @Test fun theNetworkComingBackTriesOverdueCardsAtOnceAndOnlyThose() {
    var up = true
    val failed = target(https { reply(it, if (up) 200 else 500) })
    val fresh = target(https())
    val sender = sender()
    sender.send(failed, picture(), yes)
    up = false
    repeat(4) { runLater() }
    sender.send(fresh, picture(), yes)
    up = true
    seen.clear()
    sender.sendOwedCards()
    assertEquals(listOf(8 * 60_000L, RoomLookSender.CARD_AFTER_MS, 0L), later.map { it.first })
    later.removeLast().second()
    assertTrue(CARD in seen.single().body)
    assertEquals("the fresh picture keeps its two minutes", listOf(fresh), owed)
    runLater()
    assertEquals("the old schedule is called off", 1, seen.size)
    runLater()
    assertTrue(owed.isEmpty() && later.isEmpty())
  }

  @Test fun aForgottenTargetThatIsPairedAgainStartsClean() {
    val t = target(https())
    val sender = sender()
    sender.send(t, picture(), yes)
    store.update { it.copy(owedCards = emptyList()) } // forgotten
    runLater()
    assertEquals("no card, its secret is gone", 1, seen.size)
    store.oweCard(t)
    sender.sendOwedCards()
    assertEquals("not taken for one that is still scheduled", 0L, runLater())
    assertTrue(CARD in seen[1].body)
  }

  @Test fun owedCardsWaitForAStoreThatCannotBeReadYet() {
    store.oweCard(target(https()))
    saved.unreadable = true
    val restarted = RoomLookSender(RoomLookFixtures.repository(saved), { ms, task -> later.addLast(ms to task) }, { jpeg(CARD) },
        good.trusting, 10_000L, { pauses += it }, { logs += it })
    restarted.sendOwedCards()
    assertEquals(RoomLookSender.CARD_AGAIN_MS, runLater())
    assertTrue(seen.isEmpty())
    saved.unreadable = false
    runLater()
    assertEquals(0L, runLater())
    assertTrue(CARD in seen.single().body)
    assertTrue(owed.isEmpty() && later.isEmpty())
  }

  // --- a card is never lost -------------------------------------------------------------------------

  @Test fun aFailedPictureKeepsACardOwedFromBeforeARestart() {
    val t = target(https())
    store.oweCard(t)
    assertEquals(RoomLookSent.CERTIFICATE, sender(OkHttpClient()).send(t, picture(), yes))
    assertEquals(listOf(t), owed)
  }

  @Test fun anUnexpectedFailureStillSchedulesTheCard() {
    val picture = picture()
    val sender = sender()
    val t = target(https())
    assertThrows(IllegalStateException::class.java) { sender.send(t, picture) { error("broken") } }
    assertNull(picture.bytes())
    assertEquals(listOf(t), owed)
    assertEquals(RoomLookSender.CARD_AFTER_MS, runLater())
    assertTrue(CARD in seen.single().body)
  }

  @Test fun anotherHomeAssistantDoesNotTakeTheOldOnesCard() {
    val sender = sender()
    val old = target(https())
    val new = target(https { reply(it, 200) })
    sender.send(old, picture(), yes)
    sender.send(new, picture(), yes)
    assertEquals(listOf(old, new), owed)
    seen.clear()
    runLater()
    assertTrue("the old one's card", CARD in seen.single().body && old.base.endsWith(":${seen.single().port}"))
    assertEquals("only the delivered one is cleared", listOf(new), owed)
    runLater()
    assertTrue(owed.isEmpty())
  }

  @Test fun aPictureWhoseCardCannotBeNotedIsNotSent() {
    saved.broken = true
    assertEquals(RoomLookSent.NOT_STORED, sender().send(target(https()), picture(), yes))
    assertTrue(seen.isEmpty() && later.isEmpty())
  }

  @Test fun forgettingSendsEveryOwedCardFirst() {
    val t = target(https())
    store.oweCard(target(https()))
    val sender = sender()
    sender.send(t, picture(), yes)
    val gate = RoomLookGate(store, sender::cancelPicture)
    assertEquals(RoomLookForgotten.DONE, gate.forget { sender.lastCards(it) })
    assertEquals(2, seen.count { CARD in it.body })
    assertTrue(owed.isEmpty())
    seen.clear()
    runLater()
    assertTrue("its scheduled card is called off", seen.isEmpty())
  }

  @Test fun forgettingWaitsOnlySoLongAndSaysWhenTheCardFailed() {
    store.oweCard(target(https { Thread.sleep(5_000) }))
    val sender = sender()
    val began = System.nanoTime()
    assertEquals(RoomLookForgotten.CARD_FAILED, RoomLookGate(store).forget { sender.lastCards(it, 600L) })
    assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < 4_000)
    assertTrue("the secret is erased all the same", owed.isEmpty())
  }

  // --- the permission, up to the last moment ----------------------------------------------------------

  @Test fun aPermissionThatEndedWhileWaitingSendsNothing() {
    val picture = picture()
    assertEquals(RoomLookSent.NOT_ALLOWED, sender().send(target(https()), picture) { 0L })
    assertTrue(seen.isEmpty() && later.isEmpty() && owed.isEmpty())
    assertNull(picture.bytes())
  }

  @Test fun theRetryAsksAgain() {
    val base = https { Thread.sleep(3_000) }
    val untilTheRetry = { if (pauses.isEmpty()) Long.MAX_VALUE else 0L }
    assertEquals(RoomLookSent.NOT_ALLOWED, sender(timeoutMs = 700L).send(target(base), picture(), untilTheRetry))
    assertEquals(1, pauses.size)
    assertEquals("the first try may have arrived", RoomLookSender.CARD_AFTER_MS, later.single().first)
  }

  // --- certificates ------------------------------------------------------------------------------

  @Test fun anUntrustedCertificateGetsNothing() {
    val picture = picture()
    assertEquals(RoomLookSent.CERTIFICATE, sender(OkHttpClient()).send(target(https()), picture, yes))
    nothingLeft(picture)
    assertEquals("one retry", listOf(RoomLookSender.RETRY_AFTER_MS), pauses)
  }

  @Test fun aTrustedCertificateForAnotherNameGetsNothing() {
    val picture = picture()
    assertEquals(RoomLookSent.CERTIFICATE, sender(otherName.trusting).send(target(https(otherName)), picture, yes))
    nothingLeft(picture)
  }

  @Test fun anUnreachableHomeAssistantGetsNothing() {
    val picture = picture()
    val closed = ServerSocket(0).use { it.localPort }
    assertEquals(RoomLookSent.UNREACHABLE, sender().send(target("https://$HOST:$closed"), picture, yes))
    nothingLeft(picture)
  }

  private fun nothingLeft(picture: RoomLookPicture) {
    assertTrue(seen.isEmpty())
    assertNull(picture.bytes())
    assertTrue("no card for a picture that never left", later.isEmpty())
    assertTrue(owed.isEmpty())
  }

  // --- redirects, plain HTTP, errors ----------------------------------------------------------------

  @Test fun redirectsAreNotFollowed() {
    val http = HttpServer.create(InetSocketAddress(HOST, 0), 0)
    val port = serve(http) { elsewhere += it.requestURI.path; reply(it, 200) }
    listOf(301, 302, 303, 307, 308).forEach { status ->
      seen.clear()
      val base = https { reply(it, status, "Location" to "http://$HOST:$port/elsewhere") }
      assertEquals(RoomLookSent.REFUSED, sender().send(target(base), picture(), yes))
      assertEquals(1, seen.size)
    }
    assertTrue(elsewhere.isEmpty())
  }

  @Test fun plainHttpIsNeverUsed() {
    assertNull(RoomLookTarget.of("http://$HOST:8123", HOOK))
    // A server that speaks plain HTTP on the https port: the TLS handshake fails and there is no fallback.
    val http = HttpServer.create(InetSocketAddress(HOST, 0), 0)
    val port = serve(http) { note(it); reply(it, 200) }
    assertFalse(sender(timeoutMs = 700L).send(target("https://$HOST:$port"), picture(), yes) == RoomLookSent.SENT)
    assertTrue(seen.isEmpty())
  }

  @Test fun theClientHasNoWayAround() {
    val http = RoomLookSender.locked(OkHttpClient(), 5_000L)
    assertEquals(listOf(ConnectionSpec.MODERN_TLS), http.connectionSpecs)
    assertFalse(http.followRedirects || http.followSslRedirects || http.retryOnConnectionFailure)
    val source = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }.listFiles().orEmpty().filter { it.name.startsWith("RoomLook") }.joinToString("\n") { it.readText() }
    assertFalse(Regex("sslSocketFactory|hostnameVerifier|TrustManager|certificatePinner").containsMatchIn(source))
  }

  @Test fun anErrorIsNotRetriedEvenWhenTheServerAsksForIt() {
    val base = https { reply(it, 503, "Retry-After" to "0") }
    assertEquals(RoomLookSent.REFUSED, sender().send(target(base), picture(), yes))
    assertEquals(1, seen.size)
  }

  @Test fun aSilentServerTimesOutAfterOneRetry() {
    val picture = picture()
    val base = https { Thread.sleep(3_000) }
    assertEquals(RoomLookSent.TIMEOUT, sender(timeoutMs = 700L).send(target(base), picture, yes))
    assertEquals(listOf(RoomLookSender.RETRY_AFTER_MS), pauses)
    assertNull(picture.bytes())
    assertEquals("it may have arrived, so the card is due", RoomLookSender.CARD_AFTER_MS, later.single().first)
  }

  @Test fun aWipedPictureIsNotSent() {
    val picture = picture().apply { wipe() }
    assertEquals(RoomLookSent.NO_PICTURE, sender().send(target(https()), picture, yes))
    assertTrue(seen.isEmpty() && owed.isEmpty())
  }

  // --- the log ------------------------------------------------------------------------------------

  @Test fun theLogHoldsCodesOnly() {
    val base = https()
    val sender = sender()
    sender.send(target(base), picture(), yes)
    runLater()
    sender(OkHttpClient()).send(target(base), picture(), yes)
    val codes = RoomLookSent.values().map { it.code }
    assertEquals(3, logs.size)
    logs.forEach { line -> assertTrue(line, codes.any { line == "room picture: $it" || line == "room picture card: $it" }) }
    assertFalse(logs.any { HOST in it || HOOK in it })
  }

  @Test fun anUnknownFailureCountsAsMaybeArrived() {
    assertEquals(RoomLookSent.NETWORK, RoomLookSender.outcome(IOException("https://secret")))
    assertTrue(RoomLookSent.NETWORK.mayHaveArrived)
  }

  /** A throwaway self-signed certificate, made by the JDK's keytool for each test run: no key is kept in the repo. */
  private class Certificate(subjectAltName: String) {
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
  }

  private companion object {
    const val HOST = "127.0.0.1"
    const val HOOK = RoomLookFixtures.HOOK
    const val ROOM = "THE-ROOM"
    const val CARD = "THE-CARD"
    const val ALIAS = "fixture"
    val good by lazy { Certificate("ip:$HOST") }
    val otherName by lazy { Certificate("dns:other.invalid") }
  }
}
