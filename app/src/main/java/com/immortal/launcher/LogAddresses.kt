/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Takes passwords and keys out of the addresses in a log before it leaves this Portal ([FleetDiag.logcat], the only way
 * it does). Not only for our own lines: Android 10 itself logs a camera's whole address each time a VideoView opens it
 * (MediaPlayer tries it as a content address first and logs the refusal), and nothing here can stop that. The log on the
 * device keeps it.
 */
internal object LogAddresses {
  private const val CUT = "…"
  // Two slashes, also as JSON writes them. A camera's password may have any sign in it, so up to the line's last "@".
  private val CAMERA = Regex("(rtsps?:(?:\\\\?/){2})((?:.*@)?[^\\s\"'<>]*)", RegexOption.IGNORE_CASE)
  private val WEB = Regex("((?:https?|wss?):(?:\\\\?/){2})([^\\s\"'<>]*)", RegexOption.IGNORE_CASE)

  fun redact(log: String): String {
    val cameras = CAMERA.replace(log) { it.groupValues[1] + camera(it.groupValues[2]) }
    return WEB.replace(cameras) { it.groupValues[1] + web(it.groupValues[2]) }
  }

  /** The host only: a camera's path can be a key too. */
  private fun camera(rest: String): String =
      CameraAddress.host("rtsp://$rest").let { if (it == CameraAddress.UNCLEAR) CUT else "$it/$CUT" }

  /** Host and path, without user, password, query and fragment. */
  private fun web(rest: String): String {
    val key = rest.indexOfFirst { it == '?' || it == '#' }
    val body = if (key >= 0) rest.substring(0, key) else rest
    val authority = body.takeWhile { it != '/' && it != '\\' }
    // Not a port behind the colon: a password, which may have a "/" in it.
    val login = !authority.startsWith('[') && authority.substringAfter(':', "").any { !it.isDigit() }
    val at = if (login) body.lastIndexOf('@') else authority.lastIndexOf('@')
    val shown = when {
      at >= 0 -> "$CUT@" + body.substring(at + 1)
      login -> CUT
      else -> body
    }
    return if (key >= 0) shown + rest[key] + CUT else shown
  }
}
