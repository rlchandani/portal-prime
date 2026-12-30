/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.WebAppLinks.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebAppLinksTest {
  private var now = 1_000L
  private val links = WebAppLinks { now }

  private fun intent(details: String, data: String = "//example.org/song?id=1") = "intent:$data#Intent;${details}end"

  @Test fun webAddressesAndTheBrowsersOwnKindsGoOnAsBefore() {
    for (link in listOf("https://example.org/a", "HTTP://example.org", "about:blank", "blob:https://example.org/1",
        "data:text/html,hello", "javascript:void(0)", "file:///a", "content://a/b")) {
      assertEquals(link, Step.Follow, links.step(link, mainFrame = true, tapped = true))
      assertEquals(link, Step.Follow, links.step(link, mainFrame = false, tapped = true))
    }
  }

  @Test fun aLinkForAnotherAppIsNeverFollowed() {
    for (link in listOf("market://details?id=org.example", "MAILTO:someone@example.org", "tel:100", "example-music://play",
        "android-app://org.example/https/example.org", intent("package=org.example;"), "intent:broken", "noscheme", "")) {
      now += 60_000L
      assertEquals(link, Step.Tell, links.step(link, mainFrame = true, tapped = true))
      assertEquals(link, Step.Ignore, links.step(link, mainFrame = false, tapped = true))
    }
  }

  @Test fun theWebAddressALinkNamesIsOpenedInstead() {
    val link = intent("scheme=example;package=org.example;S.browser_fallback_url=https%3A%2F%2Fexample.org%2Fa%3Fq%3Dx%2By+z;")
    assertEquals(Step.Open("https://example.org/a?q=x+y+z"), links.step(link, mainFrame = true, tapped = true))
    assertEquals("not for a frame inside the page", Step.Ignore, links.step(link, mainFrame = false, tapped = true))
  }

  @Test fun anIntentForAWebAddressNamesThatAddress() {
    assertEquals("https://example.org/song?id=1", WebAppLinks.webAddress(intent("scheme=https;package=org.example;")))
    assertEquals("the address for browsers comes first", "http://example.org/browser",
        WebAppLinks.webAddress(intent("scheme=https;S.browser_fallback_url=http%3A%2F%2Fexample.org%2Fbrowser;")))
    assertEquals("the page's own fragment stays", "https://example.org/a#part",
        WebAppLinks.webAddress(intent("scheme=https;", data = "//example.org/a#part")))
  }

  @Test fun onlyARealWebAddressIsOpenedInstead() {
    for (named in listOf("market%3A%2F%2Fdetails", "javascript%3Aalert(1)", "intent%3A%2F%2Fa%23Intent%3Bend", "file%3A%2F%2F%2Fa",
        "https%3A%2F%2F", "https%3A%2F%2Fexample.org%2F%0Aa", "%", "")) {
      assertNull(named, WebAppLinks.webAddress(intent("scheme=example;S.browser_fallback_url=$named;")))
    }
    assertNull("no host", WebAppLinks.webAddress(intent("scheme=https;", data = "//")))
  }

  @Test fun aPageThatSendsUsBackAndForthEndsWithTheSentence() {
    val link = intent("S.browser_fallback_url=https%3A%2F%2Fexample.org;")
    repeat(2) { assertEquals(Step.Open("https://example.org"), links.step(link, mainFrame = true, tapped = true)); now += 500L }
    assertEquals(Step.Tell, links.step(link, mainFrame = true, tapped = true))
    now += 60_000L
    assertEquals("later it is a new tap", Step.Open("https://example.org"), links.step(link, mainFrame = true, tapped = true))
  }

  @Test fun aPageThatSendsUsBackSlowlyWithoutATapEndsToo() {
    val link = intent("S.browser_fallback_url=https%3A%2F%2Fexample.org;")
    val open = Step.Open("https://example.org")
    repeat(3) { assertEquals(open, links.step(link, mainFrame = true, tapped = false)); now += 11_000L }
    repeat(5) { assertEquals(Step.Tell, links.step(link, mainFrame = true, tapped = false)); now += 11_000L }
    assertEquals("a tap still opens it", open, links.step(link, mainFrame = true, tapped = true))
    now += 600_000L
    assertEquals("much later it may again", open, links.step(link, mainFrame = true, tapped = false))
  }

  @Test fun tapsDoNotUseUpWhatAPageMayDoItself() {
    val link = intent("S.browser_fallback_url=https%3A%2F%2Fexample.org;")
    repeat(8) { assertEquals(Step.Open("https://example.org"), links.step(link, mainFrame = true, tapped = true)); now += 11_000L }
    assertEquals(Step.Open("https://example.org"), links.step(link, mainFrame = true, tapped = false))
  }

  @Test fun theSentenceIsNotSaidManyTimesASecond() {
    assertEquals(Step.Tell, links.step("tel:100", mainFrame = true, tapped = true))
    now += 3_999L
    assertEquals(Step.Ignore, links.step("tel:100", mainFrame = true, tapped = true))
    now += 1L
    assertEquals(Step.Tell, links.step("tel:100", mainFrame = true, tapped = true))
  }

  /** WebView can't run here, so only the text shows that the page asks the rule, and that nothing else is started. */
  @Test fun theWebPageToolAsksTheRuleAndStartsNoApp() {
    val file = listOf("src/main/java", "app/src/main/java").map { java.io.File(it, "com/immortal/launcher/WebAppActivity.kt") }.first { it.exists() }
    val source = file.readText()
    val asked = source.substringAfter("override fun shouldOverrideUrlLoading(", "").substringBefore("override fun ")
    assertEquals(true, "links.step(request.url.toString(), request.isForMainFrame, request.hasGesture())" in asked)
    val opens = source.substringAfter("private fun openInstead(", "").substringBefore("\n  }\n")
    assertEquals("a part of the page that is open never starts a page, so nothing would end \"Opening page\"", true,
        "if (contentReveal.request(url, view.url, force = failedUrl != null)) showLoading()" in opens)
    assertEquals(1, opens.split("showLoading()").size - 1)
    val stays = source.substringAfter("private fun staysHere(", "").substringBefore("\n  }\n")
    assertEquals("not over another screen", true, "tell && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)" in stays)
    assertEquals(false, "startActivity" in source)
    assertEquals(false, "startActivity" in file.resolveSibling("WebAppLinks.kt").readText())
  }
}
