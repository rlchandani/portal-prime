/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebAddressTypingTest {
  private fun becomes(vararg pairs: Pair<String, String>) = pairs.forEach { (typed, address) ->
    assertEquals(typed, address, WebAddressTyping.complete(typed))
    assertEquals("$typed: what the form shows", address, WebAddressTyping.added(typed))
    assertEquals("$typed: what is saved", address, WebPageUrl.normalize(address))
  }

  private fun refused(vararg typed: String) = typed.forEach {
    assertNull(it, WebAddressTyping.complete(it))
    assertNull(it, WebAddressTyping.added(it))
  }

  @Test fun aPublicAddressGetsHttps() = becomes(
      "example.com" to "https://example.com",
      "  www.example.com  " to "https://www.example.com",
      "example.com/a/b?day=1&x=%2F#top" to "https://example.com/a/b?day=1&x=%2F#top",
      "example.com?next=http://other.example/" to "https://example.com?next=http://other.example/",
      "bücher.example/照片" to "https://bücher.example/照片")

  /** Also where it looks a little like one at home. */
  @Test fun aPublicAddressNeverGetsHttp() = becomes(
      "example.com:8123/frame" to "https://example.com:8123/frame",
      "local.example.com" to "https://local.example.com",
      "nas.local.example.com" to "https://nas.local.example.com",
      "nas.lan.example.com" to "https://nas.lan.example.com",
      "router.box" to "https://router.box",
      "192.168.1.5.example.com" to "https://192.168.1.5.example.com",
      "example.com." to "https://example.com.",
      "example。com" to "https://example。com",
      "192.0.2.10:2283" to "https://192.0.2.10:2283",
      "172.15.0.1" to "https://172.15.0.1",
      "172.32.0.1" to "https://172.32.0.1",
      "[2001:db8::1]:8123/x" to "https://[2001:db8::1]:8123/x")

  @Test fun aPageAtHomeGetsHttp() = becomes(
      "nas" to "http://nas",
      "nas:8123" to "http://nas:8123",
      "photos_server:8080/frame" to "http://photos_server:8080/frame",
      "homeassistant.local:8123/lovelace/0" to "http://homeassistant.local:8123/lovelace/0",
      "nas.lan:8123" to "http://nas.lan:8123",
      "router.home.arpa" to "http://router.home.arpa",
      "photos.internal" to "http://photos.internal",
      "Photos.LOCAL" to "http://Photos.LOCAL",
      "10.0.0.5" to "http://10.0.0.5",
      "172.16.0.1" to "http://172.16.0.1",
      "172.31.255.1:81" to "http://172.31.255.1:81",
      "192.168.1.5:8123/frame?a=b" to "http://192.168.1.5:8123/frame?a=b",
      "[fd00::5]:8123" to "http://[fd00::5]:8123",
      "[fe80::1%25wlan0]:8080/frame" to "http://[fe80::1%25wlan0]:8080/frame")

  @Test fun aCompleteAddressIsNotTouched() {
    for (address in listOf("http://example.com", "HTTPS://Photos.local/frame", "http://192.168.1.5:8123/", "https://nas/",
        "https://reader:fixture%40pass@photos.local:8443/a/../frame/?token=%252F%26%3D&label=two+words#view")) {
      assertEquals(address, WebAddressTyping.complete(" $address "))
      assertNull("nothing was added", WebAddressTyping.added(address))
    }
  }

  @Test fun otherKindsOfAddressStayRefused() = refused("ftp://example.com/", "javascript:alert(1)", "file:///sdcard/x",
      "mailto:someone@example.com", "someone@example.com", "user:pass@example.com", "data:text/html,frame", "webcal://example.com/x")

  @Test fun halfTypedOnesAreRefused() = refused("", " ", "https://", "https//example.com", "http:/example.com", "https:example.com",
      "http:8080", "//example.com", "/frame", "?a=b", "example.com:", "example.com:70000", "example.com:80x", "living room",
      "example.com/living room", "example.com\\frame", "\nexample.com", "fe80::1", "[fe80::1")

  /** A browser would make a whole address of these, and perhaps a public one. */
  @Test fun aNumberThatIsNoWholeAddressIsRefused() =
      refused("192.168.1", "192.168.1.", "1234", "192.168.1.256", "010.8.8.8", "0x08080808", "1.2.3.4.5")
}
