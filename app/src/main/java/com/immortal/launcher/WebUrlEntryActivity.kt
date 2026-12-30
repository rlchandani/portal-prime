/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.immortal.launcher.ui.theme.PortalPrimeTheme

/** Native web-frame form: completes what was typed, then the same format validator as the source write boundaries. */
class WebUrlEntryActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      PortalPrimeTheme(darkTheme = false) {
        UrlEntryScreen(
            title = "Web page",
            fieldLabel = "Web page address",
            advancedOnly = true,
            placeholder = "example.com",
            initial = ScreensaverConfig.load(this).webUrl.orEmpty(),
            emptyHint = "Enter a web page address, for example example.com.",
            invalidHint = "This isn’t a web page address. It looks like example.com or https://example.com/page.",
            fieldHelp = "Use a web page or dashboard that this Portal can reach.",
            validHint = { added ->
              (if (added.isEmpty()) "Address format is valid. " else "This page will be used: $added\n") +
                  "The Portal still needs to be able to load this page."
            },
            primaryLabel = "Use this page",
            // What was added in front, so that it is seen before it is saved; empty when the address was complete.
            validate = { typed -> WebAddressTyping.complete(typed)?.let { WebAddressTyping.added(typed).orEmpty() } },
            onSave = { url ->
              WebAddressTyping.complete(url)?.let { ScreensaverConfig.setWebUrl(this, it) }
              approvedSourcesReturn(this)
            },
            onCancel = { finish() },
        )
      }
    }
  }
}
