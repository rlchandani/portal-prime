/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.memory.InterestWidgets
import java.net.URI
import kotlinx.coroutines.delay

/** What "Source and age under headlines" says under a headline of the household's own feeds: "BBC · 2 h". Pure. */
internal object NewsSource {
  /** The feed's own name, else its site without "www."; null when the address has none. Never more of the address. */
  fun name(feed: NewsConfig.Feed): String? =
      feed.name.trim().ifEmpty {
        // An address that is not a valid URI only means there is no site to name.
        runCatching { URI(feed.url.trim()).host }.getOrNull()?.removePrefix("www.").orEmpty()
      }.ifEmpty { null }

  fun named(feed: NewsConfig.Feed, headlines: List<NewsFeed.Headline>): List<NewsFeed.Headline> {
    val source = name(feed)
    return headlines.map { it.copy(source = source) }
  }

  /** What follows the source: " · 2 h", or "2 h" without a source; null without a date or with one in the future. */
  fun age(headline: NewsFeed.Headline, nowMs: Long): String? =
      InterestWidgets.age(headline.publishedMs, nowMs)?.let { if (headline.source == null) it else " · $it" }

  /** How often the ages move on; null with the switch off, when no timer may run. */
  fun tickMs(on: Boolean): Long? = if (on) 60_000L else null
}

/** The time the ages are counted from, moving on every minute while Home is shown; null with the switch off. */
@Composable
internal fun rememberNewsSourceTime(): State<Long>? {
  // Followed live: it can be switched from the phone while Home is open.
  val on by rememberPreferenceSnapshot(NewsSourceConfig.PREFS) { NewsSourceConfig.load(it).enabled }
  val tickMs = NewsSource.tickMs(on) ?: return null
  return produceHomeState(System.currentTimeMillis()) {
    while (true) {
      value = System.currentTimeMillis()
      delay(tickMs)
    }
  }
}

/** A headline of the household's own feeds, in both forms of the News card. [time] null draws the title alone. */
@Composable
internal fun NewsHeadlineRow(headline: NewsFeed.Headline, time: State<Long>?, onOpen: () -> Unit) {
  if (time == null) {
    NewsHeadlineTitle(headline.title, Modifier.fillMaxWidth().tvFocusableRow { onOpen() })
    return
  }
  Column(Modifier.fillMaxWidth().tvFocusableRow { onOpen() }) {
    NewsHeadlineTitle(headline.title)
    NewsSourceLine(headline, time)
  }
}

@Composable
private fun NewsHeadlineTitle(title: String, modifier: Modifier = Modifier) {
  Text(title, color = ApprovedHomePalette.Text, fontSize = 26.sp, lineHeight = 35.sp, maxLines = 2,
      overflow = TextOverflow.Ellipsis, modifier = modifier)
}

/** A long source is cut, never the age. Takes no space when neither is known. */
@Composable
private fun NewsSourceLine(headline: NewsFeed.Headline, time: State<Long>) {
  val source = headline.source
  val age = NewsSource.age(headline, time.value)
  if (source == null && age == null) return
  Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
    if (source != null) Text(source, color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    if (age != null) Text(age, color = ApprovedHomePalette.Secondary, fontSize = 18.sp, lineHeight = 24.sp, maxLines = 1)
  }
}
