/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.io.InputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.MockedConstruction
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.`when`

/** A phone that proves its pairing learns that this is its Portal; everybody else finds nothing at this path. */
class RemoteWhereisTest {
  @get:Rule val folder = TemporaryFolder()
  private val pairing = ScreensaverTestPrefs()
  private val context: Context = mock(Context::class.java)
  private val host = "192.168.1.20"
  private val nonce = "0f1e2d3c4b5a69788796a5b4c3d2e1f0"
  private val deviceId = "11111111-2222-4333-8444-555555555555"
  private lateinit var token: String
  private lateinit var files: MockedConstruction<AtomicFile>

  @Before fun pair() {
    RemotePairing.resetForTest()
    RemoteCompanionStore.forgetCachedId()
    `when`(context.applicationContext).thenReturn(context)
    `when`(context.noBackupFilesDir).thenReturn(folder.root)
    `when`(context.getSharedPreferences("remote_pairing", Context.MODE_PRIVATE)).thenReturn(pairing)
    files = mockConstruction(AtomicFile::class.java) { file, _ ->
      `when`(file.openRead()).thenAnswer { FileInputStream(folder.root.resolve("remote-companion.json")) }
    }
    folder.root.resolve("remote-companion.json").writeText("""{"deviceId":"$deviceId"}""")
    RemotePairing.setEnabled(context, true)
    token = newPhone()
  }

  @After fun close() {
    files.close()
    RemoteCompanionStore.forgetCachedId()
  }

  private fun newPhone(): String =
      (RemotePairing.redeem(context, RemotePairing.newPin()) as RemotePairing.RedeemResult.Paired).token

  private fun question(token: String = this.token, askedHost: String = host, port: Int = 8723, nonce: String = this.nonce) =
      JSONObject().put("n", nonce).put("ask", RemoteWhereis.askProof(token, nonce, askedHost, port)).toString()

  private fun post(body: String, method: String = "POST", reached: String = host, port: Int = 8723,
      headers: Map<String, String> = mapOf("content-type" to "application/json; charset=utf-8")): FleetHttpServer.Response {
    val bytes = body.toByteArray()
    return RemoteRoutes(context).handle(FleetHttpServer.Request(method, RemoteWhereis.PATH, "", headers,
        ByteArrayInputStream(bytes), bytes.size, localAddress = reached, localPort = port))
  }

  private fun text(response: FleetHttpServer.Response) = String(response.jsonBytes!!)

  private fun assertNothingHere(response: FleetHttpServer.Response) {
    val unknown = RemoteRoutes(context).handle(FleetHttpServer.Request("POST", "/remote/no-such-path", "", emptyMap(),
        ByteArrayInputStream(ByteArray(0)), 0))
    assertEquals(404, response.status)
    assertEquals("as a Portal that doesn't know the question", text(unknown), text(response))
  }

  /** The phone's `PortalAddressProofTest` has the same values. */
  @Test fun theProofsAreTheOnesThePhoneComputes() {
    val known = "00112233445566778899aabbccddeeff"
    assertEquals("37a2b1fb68255e671ee1bcd12d8f926ef6178c32b5df53f114663045ee57d0b6",
        RemoteWhereis.askProof(known, nonce, host, 8723))
    assertEquals("4cbfbddd15b89185b5c421d73d2374c664332b39f09f80ccaef9163bc36912ae",
        RemoteWhereis.hereProof(known, nonce, host, 8723, "11111111-2222-4333-8444-555555555555"))
  }

  @Test fun aPairedPhoneGetsThisPortalsIdAndProof() {
    newPhone() // it isn't the only one, and the last one isn't meant
    val response = post(question())
    assertEquals(200, response.status)
    val answer = JSONObject(text(response))
    assertEquals(deviceId, answer.getString("id"))
    assertEquals(RemoteWhereis.hereProof(token, nonce, host, 8723, deviceId), answer.getString("here"))
    assertFalse("the token stays here", text(response).contains(token))
  }

  /** A false Portal at .66 was asked by the phone and passes the question on, as it is or with our address in it. */
  @Test fun aQuestionPassedOnFromAnotherAddressIsNotAnswered() {
    assertNothingHere(post(question(askedHost = "192.168.1.66")))
    assertNothingHere(post(question(port = 8724)))
    val passedOn = JSONObject(question(askedHost = "192.168.1.66")).put("host", host).put("port", 8723).toString()
    assertNothingHere(post(passedOn, headers = mapOf("content-type" to "application/json", "host" to "192.168.1.66:8723")))
  }

  @Test fun theAnswerIsForOneQuestionOnly() {
    val other = "f".repeat(32)
    assertNotEquals(JSONObject(text(post(question()))).getString("here"),
        JSONObject(text(post(question(nonce = other)))).getString("here"))
    val mixed = JSONObject(question()).put("n", other).toString()
    assertNothingHere(post(mixed))
  }

  @Test fun strangersFindNothing() {
    assertNothingHere(post(question(token = "ffeeddccbbaa99887766554433221100")))
    for (body in listOf("{}", "not json", "[]", """{"n":"$nonce"}""", """{"n":"$nonce","ask":""}""", """{"n":"$nonce","ask":7}""",
        JSONObject(question()).put("n", nonce.uppercase()).toString(), ""))
      assertNothingHere(post(body))
    assertNothingHere(post(question(), method = "GET"))
    assertNothingHere(post(question(), headers = mapOf("content-type" to "text/plain")))
    assertNothingHere(post(question(), headers = mapOf("content-type" to "application/json", "origin" to "https://example.com")))
  }

  @Test fun aBodyThatIsTooLargeIsNotRead() {
    val untouchable = object : InputStream() { override fun read(): Int = throw AssertionError("read") }
    assertNothingHere(RemoteRoutes(context).handle(FleetHttpServer.Request("POST", RemoteWhereis.PATH, "",
        mapOf("content-type" to "application/json"), untouchable, RemoteWhereis.MAX_BODY + 1, localAddress = host, localPort = 8723)))
  }

  @Test fun aRemovedOrExpiredPhoneAndARemoteThatIsOffFindNothing() {
    RemotePairing.setEnabled(context, false)
    assertNothingHere(post(question()))
    RemotePairing.setEnabled(context, true)
    assertEquals(200, post(question()).status)
    val later = System.currentTimeMillis() + RemoteSessionPolicy.IDLE_EXPIRY_MS + 60_000
    assertEquals(null, RemotePairing.sessionMatching(context, later) { it == token })
    token = newPhone()
    RemotePairing.revokeSession(context, RemoteSessionPolicy.idOf(token))
    assertNothingHere(post(question()))
  }

  @Test fun aStoreThatCannotBeReadAndABodyThatBreaksOffLookTheSame() {
    val broken = object : InputStream() { override fun read(): Int = throw java.io.IOException("reset") }
    assertNothingHere(RemoteRoutes(context).handle(FleetHttpServer.Request("POST", RemoteWhereis.PATH, "",
        mapOf("content-type" to "application/json"), broken, 100, localAddress = host, localPort = 8723)))
    folder.root.resolve("remote-companion.json").writeText("damaged")
    RemoteCompanionStore.forgetCachedId()
    assertNothingHere(post(question()))
  }

  @Test fun askingWritesNothing() {
    val token = token
    val before = pairing.all.toMap()
    post(question())
    RemotePairing.sessionMatching(context, System.currentTimeMillis() + RemoteSessionPolicy.IDLE_EXPIRY_MS + 60_000) { it == token }
    assertEquals(before, pairing.all.toMap())
  }

  @Test fun askingDoesNotKeepAPairingAlive() {
    val before = RemotePairing.sessions(context).single().lastSeenMs
    assertEquals(token, RemotePairing.sessionMatching(context, before + 24L * 60 * 60 * 1000) { it == token })
    assertEquals(before, RemotePairing.sessions(context).single().lastSeenMs)
  }

}
