/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * What of a camera's address may be on the screen. It can have a password (`rtsp://user:pass@host`) or a key (`?token=`)
 * in it, and it may be typed wrongly or only halfway: where it can be read in two ways, more is hidden rather than less.
 * Only for showing; what is saved and played stays as typed.
 */
internal object CameraAddress {
  /** Instead of the host, when it isn't certain which part that is. */
  const val UNCLEAR = "Saved network camera"
  private const val DOT = '•'

  private val SCHEME = Regex("^\\s*[A-Za-z][A-Za-z0-9+.-]*://")
  private val AUTHORITY = Regex("(\\[[0-9A-Fa-f:.]+\\]|[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*\\.?)(?::\\d{0,5})?")
  /** Starts with a host, not with a user: it has a dot or is IPv6, and only a port follows. */
  private val HOST_FIRST = Regex("(?:\\[[^\\]@]*\\]?|[^:/?#@]*\\.[^:/?#@]*)(?::\\d{0,5})?(?:[/?#].*)?", RegexOption.DOT_MATCHES_ALL)
  private val PORT_AND_PATH = Regex("[^:/?#@]+:\\d{1,5}/.*", RegexOption.DOT_MATCHES_ALL)

  /** The host alone, without user, password, port, path or key; [UNCLEAR] when in doubt. */
  fun host(address: String): String {
    val text = address.trim()
    val scheme = SCHEME.find(text) ?: return UNCLEAR
    val body = text.substring(scheme.range.last + 1)
    val authority = body.takeWhile { it !in "/?#\\" }
    // An "@" further on: the password may have a "/" in it, and what stands before is part of it.
    if ('@' in body.substring(authority.length)) return UNCLEAR
    return AUTHORITY.matchEntire(authority.substringAfterLast('@'))?.groupValues?.get(1) ?: UNCLEAR
  }

  /** [address] with a dot for each letter of the password and of what follows "?" or "#"; as long as before. */
  fun dotted(address: String): String {
    val hidden = secrets(address)
    if (hidden.isEmpty()) return address
    return String(CharArray(address.length) { at -> if (hidden.any { at in it }) DOT else address[at] })
  }

  fun hasSecret(address: String): Boolean = secrets(address).isNotEmpty()

  private fun secrets(address: String): List<IntRange> {
    val start = SCHEME.find(address)?.let { it.range.last + 1 } ?: 0
    val body = address.substring(start)
    val key = body.indexOfFirst { it == '?' || it == '#' }
    val colon = body.indexOf(':')
    val hostFirst = HOST_FIRST.matches(body)
    val at = (if (hostFirst && key >= 0) body.substring(0, key) else body).lastIndexOf('@')
    val login = when {
      // A user without a password may be a key.
      at >= 0 -> (if (colon in 0 until at) colon + 1 else 0) until at
      // Being typed: the "@" is still to come.
      colon >= 0 && !hostFirst && !PORT_AND_PATH.matches(body) -> colon + 1 until body.length
      else -> IntRange.EMPTY
    }
    val rest = if (key >= 0) key + 1 until body.length else IntRange.EMPTY
    return listOf(login, rest).filterNot { it.isEmpty() }.map { it.first + start..it.last + start }
  }
}

/** [CameraAddress.dotted] in a text field. */
internal object CameraAddressDots : VisualTransformation {
  override fun filter(text: AnnotatedString): TransformedText =
      TransformedText(AnnotatedString(CameraAddress.dotted(text.text)), OffsetMapping.Identity)
}

/** Whether the password in an address field is readable: only after "Show password", until the page is left. */
@Stable
internal class CameraPasswordShown {
  var shown by mutableStateOf(false)
    private set

  fun toggle() { shown = !shown }

  fun hide() { shown = false }

  /** At the event itself: a page that is stopped may not be composed again before it is back. */
  fun onEvent(event: Lifecycle.Event) { if (event == Lifecycle.Event.ON_PAUSE) hide() }
}

/** For a field with [address]. Also hidden again when nothing in it is secret, so the next camera starts with dots. */
@Composable
internal fun rememberCameraPasswordShown(address: String): CameraPasswordShown {
  val password = remember { CameraPasswordShown() }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(lifecycle) {
    val observer = LifecycleEventObserver { _, event -> password.onEvent(event) }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }
  val keep = LocalApprovedLauncherPageActive.current && CameraAddress.hasSecret(address)
  LaunchedEffect(keep) { if (!keep) password.hide() }
  return password
}
