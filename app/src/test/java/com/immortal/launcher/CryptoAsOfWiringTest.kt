/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Both forms of the Crypto card hand the time of old prices to the card, which draws it above the rows. */
class CryptoAsOfWiringTest {
  private fun body(file: String, function: String): String {
    val root = listOf(File("src/main/java/com/immortal/launcher"), File("app/src/main/java/com/immortal/launcher"))
        .first { it.isDirectory }
    val source = File(root, file).readText()
    assertTrue("$function is in $file", "fun $function(" in source)
    return source.substringAfter("fun $function(").substringBefore("\n}\n")
  }

  private fun passesTheTimeOn(file: String, function: String) {
    val body = body(file, function)
    assertTrue("$function works out the line", "val asOf = CryptoWidgetStatus.asOf(crypto.load, crypto.time," in body)
    val shell = body.substringAfter("ImmortalWidgetShell(", "").substringBefore(") {\n")
    assertTrue("$function gives the line to its card", "asOf = asOf" in shell)
    assertTrue("$function makes room for the line", "older = asOf != null" in body)
  }

  @Test fun theCardPassesTheTimeOn() = passesTheTimeOn("HomeFeedWidgets.kt", "ImmortalCryptoWidget")

  @Test fun theCardWithLearnedCoinsPassesTheTimeOn() = passesTheTimeOn("HomeInterestWidgets.kt", "LearnedCryptoWidget")

  @Test fun theTimeIsThatOfThePricesShown() {
    assertTrue("HomeCrypto(coins, load, rememberCryptoTime(load))" in body("HomeFeedWidgets.kt", "rememberHomeCrypto"))
  }
}
