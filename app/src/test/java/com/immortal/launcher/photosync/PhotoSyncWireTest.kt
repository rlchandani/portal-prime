package com.immortal.launcher.photosync

import com.immortal.launcher.CallMessageCrypto
import com.immortal.launcher.HouseholdMessage
import com.immortal.launcher.HouseholdSeal
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class PhotoSyncWireTest {
  private val key = ByteArray(32) { it.toByte() }
  private val other = ByteArray(32) { (it + 1).toByte() }
  private val now = 1_700_000_000_000L

  @Test fun aSignedRequestVerifiesOnceAndOnlyWithItsOwnBodyAndType() {
    val body = """{"h":"${"a".repeat(64)}"}"""
    val header = PhotoSyncWire.requestHeader(key, PhotoSyncWire.FETCH_TYPE, "portal-a", "n1", now, body)!!
    val replay = HouseholdMessage.ReplayGuard()
    assertNull("swapped body", PhotoSyncWire.verifyRequest(header, PhotoSyncWire.FETCH_TYPE, "{}", key, now, HouseholdMessage.ReplayGuard(), "me"))
    assertNull("other type", PhotoSyncWire.verifyRequest(header, PhotoSyncWire.EXCHANGE_TYPE, body, key, now, HouseholdMessage.ReplayGuard(), "me"))
    assertNull("other key", PhotoSyncWire.verifyRequest(header, PhotoSyncWire.FETCH_TYPE, body, other, now, HouseholdMessage.ReplayGuard(), "me"))
    assertNull("stale", PhotoSyncWire.verifyRequest(header, PhotoSyncWire.FETCH_TYPE, body, key, now + 600_000, HouseholdMessage.ReplayGuard(), "me"))
    assertNull("from ourselves", PhotoSyncWire.verifyRequest(header, PhotoSyncWire.FETCH_TYPE, body, key, now, HouseholdMessage.ReplayGuard(), "portal-a"))
    assertEquals(PhotoSyncWire.Caller("portal-a", "n1"), PhotoSyncWire.verifyRequest(header, PhotoSyncWire.FETCH_TYPE, body, key, now, replay, "me"))
    assertNull("replayed", PhotoSyncWire.verifyRequest(header, PhotoSyncWire.FETCH_TYPE, body, key, now, replay, "me"))
  }

  @Test fun repliesAreBoundToTheRequestNonce() {
    val sig = PhotoSyncWire.signReply(key, "n1", "payload")
    assertTrue(PhotoSyncWire.verifyReply(key, "n1", "payload", sig))
    assertFalse(PhotoSyncWire.verifyReply(key, "n2", "payload", sig))
    assertFalse(PhotoSyncWire.verifyReply(key, "n1", "other", sig))
    assertFalse(PhotoSyncWire.verifyReply(key, "n1", "payload", null))
  }

  @Test fun theSealedIndexOpensOnlyForThisFeatureNonceAndDirection() {
    val sealed = PhotoSyncWire.SEAL.seal(key, "n1", HouseholdSeal.REQUEST, "{\"x\":1}")
    assertEquals("{\"x\":1}", PhotoSyncWire.SEAL.open(key, "n1", HouseholdSeal.REQUEST, sealed))
    assertNull(PhotoSyncWire.SEAL.open(key, "n2", HouseholdSeal.REQUEST, sealed))
    assertNull(PhotoSyncWire.SEAL.open(key, "n1", HouseholdSeal.RESPONSE, sealed))
    val reminders = HouseholdSeal("hearthpane-reminders-seal|v1", "hearthpane-reminders", 1 shl 20)
    assertNull("another feature's seal never opens it", reminders.open(key, "n1", HouseholdSeal.REQUEST, sealed))
  }

  @Test fun aPhotoTransferRoundTripsAndATamperedOrMisKeyedStreamFails() {
    val hash = "c".repeat(64)
    val plain = ByteArray(200_000) { (it % 251).toByte() }
    val transfer = PhotoSyncWire.transferKey(key, hash, "n1")
    val sealed = ByteArrayOutputStream().also { CallMessageCrypto.seal(transfer, hash, ByteArrayInputStream(plain), plain.size.toLong(), it) }.toByteArray()
    assertEquals(CallMessageCrypto.sealedLength(plain.size.toLong()), sealed.size.toLong())
    fun open(bytes: ByteArray, k: ByteArray): ByteArray {
      val out = ByteArrayOutputStream()
      CallMessageCrypto.Opener(k, hash, bytes.size.toLong()) { _, _, b, n -> out.write(b, 0, n) }.apply { write(bytes); finish() }
      return out.toByteArray()
    }
    assertArrayEquals(plain, open(sealed, transfer))
    assertThrows(CallMessageCrypto.Tampered::class.java) { open(sealed, PhotoSyncWire.transferKey(key, hash, "n2")) }
    val flipped = sealed.copyOf().also { it[1000] = (it[1000] + 1).toByte() }
    assertThrows(CallMessageCrypto.Tampered::class.java) { open(flipped, transfer) }
  }

  @Test fun signalsCarryOnlyAPrivateLanAddressAndSaneFields() {
    val good = PhotoSyncWire.signalBody(PhotoSyncWire.Signal("0123456789ab", "192.168.4.70", 8723, 17))
    assertEquals(PhotoSyncWire.Signal("0123456789ab", "192.168.4.70", 8723, 17), PhotoSyncWire.parseSignal(good))
    assertNull(PhotoSyncWire.parseSignal(JSONObject(good.toString()).put("h", "8.8.8.8")))
    assertNull(PhotoSyncWire.parseSignal(JSONObject(good.toString()).put("p", 0)))
    assertNull(PhotoSyncWire.parseSignal(JSONObject(good.toString()).put("d", "zz")))
    assertNull(PhotoSyncWire.parseSignal(JSONObject(good.toString()).put("n", -1)))
  }
}
